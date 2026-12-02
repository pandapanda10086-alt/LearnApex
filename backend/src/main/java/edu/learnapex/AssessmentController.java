package edu.learnapex;

import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Statement;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class AssessmentController {
    private final JdbcTemplate db;
    private final IdentityController identity;
    private final ObjectMapper json;
    private final RestClient python;
    private final MasteryService mastery;

    AssessmentController(JdbcTemplate db, IdentityController identity, ObjectMapper json, MasteryService mastery,
                         @Value("${learnapex.algorithm-url}") String algorithm) {
        this.db=db; this.identity=identity; this.json=json; this.mastery=mastery;
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(25));
        python=RestClient.builder().baseUrl(algorithm).requestFactory(factory).build();
    }

    record Plan(String title,int depth,int durationSeconds,String mode) {}
    record Submission(String eventId,String versionId,List<Integer> selection) {}

    @GetMapping("/courses/{course}/assessments")
    List<Map<String,Object>> plans(@PathVariable long course,@CookieValue(name="learnapex_session",required=false) String token) {
        var actor=identity.requireSession(token).account();
        boolean student=actor.role().equals("STUDENT");
        scope(course,actor,student,false);
        return db.queryForList("""
            SELECT CAST(id AS CHAR) id,title,state,depth,duration_sec,mode,algorithm_version,input_digest,artifact_digest,failure
            FROM assessment_build WHERE course_id=? AND (?=FALSE OR state='PUBLISHED') ORDER BY id DESC
            """,course,student);
    }

    @PostMapping("/courses/{course}/assessments")
    Map<String,Object> build(@PathVariable long course,@RequestBody Plan input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        var actor=identity.requireWrite(token,csrf).account();
        scope(course,actor,false,false);
        if(input.title()==null || input.title().isBlank() || input.title().length()>120 ||
           input.durationSeconds()<60 || input.durationSeconds()>3600 || input.depth()<1 || input.depth()>10) throw fail(422);
        String mode=input.mode()==null?"ADAPTIVE":input.mode();
        if(!Set.of("ADAPTIVE","FIXED").contains(mode)) throw fail(422);
        var questions=db.queryForList("""
            SELECT CAST(v.id AS CHAR) id,v.difficulty FROM question q
            JOIN question_version v ON q.active_version_id=v.id
            WHERE q.course_id=? AND v.state='PUBLISHED' ORDER BY v.id LIMIT 151
            """,course);
        for(var item:questions) item.put("groups",groups(item.get("id")));
        String data=write(questions);
        String digest=hash(data);
        long id=insert("""
            INSERT INTO assessment_build(course_id,author_id,title,depth,duration_sec,input_digest,input_data,mode)
            VALUES (?,?,?,?,?,?,?,?)
            """,course,actor.id(),input.title().strip(),input.depth(),input.durationSeconds(),digest,data,mode);
        try {
            if(questions.size()<input.depth() || questions.size()>150) throw new IllegalArgumentException("Bank must contain depth–150 published questions");
            String artifact=python.post().uri("/internal/assessment/build").body(Map.of(
                "inputDigest",digest,"depth",input.depth(),"questions",questions,"mode",mode)).retrieve().body(String.class);
            JsonNode parsed=validate(data,digest,input.depth(),artifact,mode);
            db.update("""
                UPDATE assessment_build SET artifact=?,artifact_digest=?,algorithm_version=?,state='READY' WHERE id=?
                """,artifact,hash(artifact),parsed.path("version").asText(),id);
            return Map.of("id",Long.toString(id),"state","READY");
        } catch(RuntimeException exception) {
            String message=exception instanceof IllegalArgumentException ? exception.getMessage() : exception.getClass().getSimpleName();
            db.update("UPDATE assessment_build SET state='FAILED',failure=? WHERE id=?",message,id);
            return Map.of("id",Long.toString(id),"state","FAILED","failure",message);
        }
    }

    @PostMapping("/courses/{course}/assessments/{plan}/publish")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void publish(@PathVariable long course,@PathVariable long plan,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        scope(course,identity.requireWrite(token,csrf).account(),false,true);
        var row=one("SELECT * FROM assessment_build WHERE id=? AND course_id=? FOR UPDATE",plan,course);
        if(!"READY".equals(row.get("state"))) throw fail(409);
        String artifact=(String)row.get("artifact");
        try {
            if(artifact==null || !hash(artifact).equals(row.get("artifact_digest"))) throw new IllegalArgumentException();
            var validated=validate((String)row.get("input_data"),(String)row.get("input_digest"),
                ((Number)row.get("depth")).intValue(),artifact,row.get("mode").toString());
            if(!validated.path("version").asText().equals(row.get("algorithm_version")))
                throw new IllegalArgumentException();
        } catch(RuntimeException exception) { throw fail(422); }
        db.update("UPDATE assessment_build SET state='PUBLISHED' WHERE id=?",plan);
    }

    @PostMapping("/assessments/{plan}/attempts")
    @Transactional
    Map<String,Object> start(@PathVariable long plan,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        var actor=student(identity.requireWrite(token,csrf).account());
        var row=one("SELECT * FROM assessment_build WHERE id=? AND state='PUBLISHED'",plan);
        scope(((Number)row.get("course_id")).longValue(),actor,true,false);
        db.update("""
            INSERT INTO assessment_attempt(plan_id,user_id,expires_at)
            VALUES (?,?,TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(3))) ON DUPLICATE KEY UPDATE id=id
            """,plan,actor.id(),row.get("duration_sec"));
        return snapshot(attempt(plan,actor.id()),row);
    }

    @GetMapping("/assessments/{plan}/attempt")
    @Transactional
    Map<String,Object> resume(@PathVariable long plan,@CookieValue(name="learnapex_session",required=false) String token) {
        var actor=student(identity.requireSession(token).account());
        return snapshot(attempt(plan,actor.id()),one("SELECT * FROM assessment_build WHERE id=?",plan));
    }

    @PostMapping("/assessments/{plan}/answers")
    @Transactional
    Map<String,Object> answer(@PathVariable long plan,@RequestBody Submission input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        var actor=student(identity.requireWrite(token,csrf).account());
        if(input.eventId()==null || !input.eventId().matches("[A-Za-z0-9_-]{1,64}") ||
            input.selection()==null || input.selection().isEmpty() || input.selection().size()>10 ||
            input.selection().stream().anyMatch(Objects::isNull) ||
            new HashSet<>(input.selection()).size()!=input.selection().size()) throw fail(422);
        var attempt=attempt(plan,actor.id());
        var build=one("SELECT * FROM assessment_build WHERE id=?",plan);
        String selection=write(new TreeSet<>(input.selection()));
        var existing=db.queryForList("""
            SELECT CAST(version_id AS CHAR) version_id,selection FROM assessment_answer WHERE attempt_id=? AND request_key=? FOR UPDATE
            """,attempt.get("id"),input.eventId());
        if(!existing.isEmpty()) {
            if(!existing.get(0).get("version_id").equals(input.versionId()) ||
               !read(selection).equals(read(existing.get(0).get("selection").toString()))) throw fail(409);
            return snapshot(attempt,build);
        }
        if(!"OPEN".equals(attempt.get("state"))) throw fail(409);
        if(expired(attempt)) return snapshot(attempt,build);
        var branch=attempt.get("branch").toString();
        var node=node(build,branch);
        if(!node.path("id").asText().equals(input.versionId())) throw fail(409);
        var question=one("SELECT type,options,answer FROM question_version WHERE id=?",input.versionId());
        int size=read(question.get("options").toString()).size();
        if(input.selection().stream().anyMatch(index->index<0 || index>=size) ||
           (!"MULTIPLE".equals(question.get("type")) && input.selection().size()!=1)) throw fail(422);
        boolean correct=read(selection).equals(read(question.get("answer").toString()));
        db.update("INSERT INTO assessment_answer(attempt_id,step,version_id,request_key,selection,correct,answered_at) VALUES (?,?,?,?,?,?,UTC_TIMESTAMP(3))",attempt.get("id"),branch.length(),
            input.versionId(),input.eventId(),selection,correct);
        long version=Long.parseLong(input.versionId());
        if(!correct) mastery.enqueue(actor.id(),version);
        mastery.record(actor.id(),version,"assessment:"+attempt.get("id")+":"+branch.length(),correct);
        String next=branch+(correct?"1":"0");
        db.update("UPDATE assessment_attempt SET branch=? WHERE id=?",next,attempt.get("id"));
        attempt.put("branch",next);
        return snapshot(attempt,build);
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=30000)
    @Transactional
    void settleExpired() {
        var expired=db.queryForList("""
            SELECT id,plan_id,user_id FROM assessment_attempt
            WHERE state='OPEN' AND expires_at<=UTC_TIMESTAMP(3) ORDER BY expires_at,id LIMIT 100
            """);
        for(var row:expired) {
            long plan=((Number)row.get("plan_id")).longValue();
            long user=((Number)row.get("user_id")).longValue();
            snapshot(attempt(plan,user),one("SELECT * FROM assessment_build WHERE id=?",plan));
        }
    }

    private Map<String,Object> snapshot(Map<String,Object> attempt,Map<String,Object> build) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",attempt.get("id").toString());
        result.put("expiresAt",attempt.get("expiry_iso"));
        String state=attempt.get("state").toString();
        if(!"OPEN".equals(state)) {
            result.put("state",state); result.put("report",read(attempt.get("report").toString()));
            return result;
        }
        String branch=attempt.get("branch").toString();
        var node=node(build,branch);
        if(node.isNull() || expired(attempt)) {
            state=node.isNull()?"COMPLETED":"EXPIRED";
            var report=report(attempt.get("id"),build);
            db.update("UPDATE assessment_attempt SET state=?,report=? WHERE id=?",state,write(report),attempt.get("id"));
            result.put("state",state); result.put("report",report);
            return result;
        }
        var question=one("SELECT type,stem,options,difficulty FROM question_version WHERE id=?",node.path("id").asText());
        question.put("id",node.path("id").asText());
        question.put("options",read(question.get("options").toString()));
        result.put("question",question); result.put("state","OPEN"); result.put("step",branch.length()+1);
        return result;
    }

    private List<Map<String,Object>> report(Object attempt,Map<String,Object> build) {
        var rows=db.queryForList("SELECT CAST(version_id AS CHAR) version_id,correct FROM assessment_answer WHERE attempt_id=? FOR UPDATE",attempt);
        Map<String,Set<String>> points=new TreeMap<>();
        Map<String,Set<String>> direct=new HashMap<>();
        for(var question:read(build.get("input_data").toString())) {
            Set<String> tags=new TreeSet<>();
            question.path("groups").forEach(group->group.forEach(point->tags.add(point.asText())));
            String id=question.path("id").asText();
            points.put(id,tags);
            var required=new HashSet<>(tags);
            for(var group:question.path("groups")) {
                Set<String> combination=new HashSet<>();
                group.forEach(point->combination.add(point.asText()));
                required.retainAll(combination);
            }
            direct.put(id,required);
        }
        Map<String,int[]> counts=new TreeMap<>();
        for(var tags:points.values()) for(String tag:tags) counts.putIfAbsent(tag,new int[2]);
        Set<String> inferred=new HashSet<>();
        List<JsonNode> edges=new ArrayList<>();
        read(build.get("artifact").toString()).path("forest").forEach(edges::add);
        for(var row:rows) {
            String id=row.get("version_id").toString();
            boolean correct=Boolean.TRUE.equals(row.get("correct")) || (row.get("correct") instanceof Number n && n.intValue()!=0);
            for(String point:direct.get(id)) {
                counts.get(point)[0]++;
                if(correct) counts.get(point)[1]++;
            }
            if(correct) {
                Set<String> descendants=new HashSet<>(Set.of(id));
                boolean changed;
                do {
                    changed=false;
                    for(var edge:edges) if(edge.get(2).asText().equals("AND") && descendants.contains(edge.get(0).asText()))
                        changed|=descendants.add(edge.get(1).asText());
                } while(changed);
                descendants.remove(id);
                descendants.forEach(child->inferred.addAll(points.get(child)));
            }
        }
        var names=db.queryForList("SELECT CAST(id AS CHAR) id,name FROM knowledge_point WHERE course_id=?",build.get("course_id"));
        Map<String,String> labels=new HashMap<>();
        names.forEach(item->labels.put(item.get("id").toString(),item.get("name").toString()));
        List<Map<String,Object>> result=new ArrayList<>();
        counts.forEach((id,value)->result.add(Map.of("id",id,"name",labels.getOrDefault(id,id),
            "observed",value[0],"correct",value[1],
            "evidence",value[0]>0?"OBSERVED":inferred.contains(id)?"INFERRED":"UNKNOWN")));
        return result;
    }

    private List<List<Long>> groups(Object id) {
        Map<Integer,List<Long>> grouped=new TreeMap<>();
        db.query("""
            SELECT c.ordinal,i.knowledge_id FROM question_combo c JOIN question_combo_item i ON i.combo_id=c.id
            WHERE c.question_version_id=? ORDER BY c.ordinal,i.knowledge_id
            """,row->{grouped.computeIfAbsent(row.getInt(1),key->new ArrayList<>()).add(row.getLong(2));},id);
        return new ArrayList<>(grouped.values());
    }

    private JsonNode validate(String input,String digest,int depth,String artifact,String mode) {
        if(artifact==null || artifact.length()>2500000 || !hash(input).equals(digest))
            throw new IllegalArgumentException("Artifact or input digest invalid");
        var result=read(artifact);
        if(!"assessment-1".equals(result.path("version").asText()) ||
            !digest.equals(result.path("inputDigest").asText()) || depth!=result.path("depth").asInt() || !mode.equals(result.path("mode").asText("ADAPTIVE")))
            throw new IllegalArgumentException("Artifact version, depth or digest mismatch");
        Set<String> ids=new HashSet<>();
        read(input).forEach(item->ids.add(item.path("id").asText()));
        for(String field:List.of("forest","graph")) {
            if(!result.path(field).isArray()) throw new IllegalArgumentException("Missing relationship edges");
            for(var edge:result.path(field)) if(!edge.isArray() || edge.size()!=3 ||
                !ids.contains(edge.get(0).asText()) || !ids.contains(edge.get(1).asText()) ||
                !Set.of("AND","OR").contains(edge.get(2).asText()))
                throw new IllegalArgumentException("Invalid relationship edge");
        }
        validateNode(result.path("tree"),depth,ids,new HashSet<>());
        return result;
    }

    private void validateNode(JsonNode node,int depth,Set<String> ids,Set<String> path) {
        if(depth==0 && node.isNull()) return;
        String id=node.path("id").asText();
        if(depth==0 || !ids.contains(id) || !path.add(id)) throw new IllegalArgumentException("Invalid decision tree path");
        validateNode(node.path("correct"),depth-1,ids,path);
        validateNode(node.path("incorrect"),depth-1,ids,path);
        path.remove(id);
    }

    private JsonNode node(Map<String,Object> build,String branch) {
        var node=read(build.get("artifact").toString()).path("tree");
        for(char direction:branch.toCharArray()) node=node.path(direction=='1'?"correct":"incorrect");
        return node;
    }

    private Map<String,Object> attempt(long plan,long user) {
        return one("""
            SELECT *,DATE_FORMAT(expires_at,'%Y-%m-%dT%H:%i:%s.%fZ') AS expiry_iso,UTC_TIMESTAMP(3)>=expires_at AS expired FROM assessment_attempt
            WHERE plan_id=? AND user_id=? FOR UPDATE
            """,plan,user);
    }

    private boolean expired(Map<String,Object> attempt) { return Boolean.TRUE.equals(attempt.get("expired")) ||
        (attempt.get("expired") instanceof Number n && n.intValue()!=0); }

    private void scope(long course,IdentityController.Account actor,boolean student,boolean lock) {
        if(!student && !actor.role().equals("TEACHER")) throw fail(403);
        one("""
            SELECT c.id FROM course c WHERE c.id=? AND
            ((?=TRUE AND c.state='PUBLISHED') OR (?=FALSE AND c.state<>'ARCHIVED'
            AND EXISTS(SELECT 1 FROM course_member m WHERE m.user_id=? AND m.course_id=c.id AND m.active)))
            """+(lock?" FOR UPDATE":""),course,student,student,actor.id());
    }

    private IdentityController.Account student(IdentityController.Account actor) {
        if(!actor.role().equals("STUDENT")) throw fail(403);
        return actor;
    }

    private Map<String,Object> one(String sql,Object... values) {
        var rows=db.queryForList(sql,values);
        if(rows.isEmpty()) throw fail(404);
        return rows.get(0);
    }

    private long insert(String sql,Object... values) {
        var keys=new GeneratedKeyHolder();
        db.update(connection->{
            var stmt=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            for(int i=0;i<values.length;i++) stmt.setObject(i+1,values[i]);
            return stmt;
        },keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private JsonNode read(String text) {
        try { return json.readTree(text); } catch(Exception ex) { throw new IllegalArgumentException("Invalid assessment JSON"); }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); } catch(Exception ex) { throw new IllegalArgumentException("Invalid assessment data"); }
    }

    private String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static ResponseStatusException fail(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
