package edu.learnapex;

import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class InsightController {
    private final JdbcTemplate db;
    private final IdentityController identity;
    private final ObjectMapper json;
    private final RestClient python;
    private final String salt;

    InsightController(JdbcTemplate db, IdentityController identity, ObjectMapper json,
        @Value("${learnapex.algorithm-url}") String algorithm,
        @Value("${RECOMMENDATION_SALT:}") String salt) {
        this.db=db; this.identity=identity; this.json=json; this.salt=salt;
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(45));
        python=RestClient.builder().baseUrl(algorithm).requestFactory(factory).build();
    }

    @GetMapping("/courses/{course}/analytics")
    Object analytics(@PathVariable long course,@RequestParam(defaultValue="false") boolean csv,
            @CookieValue(name="learnapex_session",required=false) String token) {
        var actor=identity.requireSession(token).account();
        if(!actor.role().equals("TEACHER")) throw failure(403);
        if(db.queryForList("SELECT 1 FROM course_member WHERE course_id=? AND user_id=? AND active",course,actor.id()).isEmpty())
            throw failure(404);
        var rows=db.queryForList("""
            SELECT a.state,a.report FROM assessment_attempt a JOIN assessment_build b ON b.id=a.plan_id
            WHERE b.course_id=? AND a.state IN ('COMPLETED','EXPIRED') ORDER BY a.id
            """,course);
        Map<String,Stat> stats=new TreeMap<>();
        for(var row:rows) for(var tag:read(row.get("report").toString())) {
            var stat=stats.computeIfAbsent(tag.path("id").asText(),key->new Stat(tag.path("name").asText()));
            stat.observed+=tag.path("observed").asInt();
            stat.correct+=tag.path("correct").asInt();
        }
        var points=stats.entrySet().stream().map(e->Map.of("id",e.getKey(),"name",e.getValue().name,
            "observed",e.getValue().observed,"correct",e.getValue().correct,
            "weak",weak(e.getValue().observed,e.getValue().correct))).toList();
        if(!csv) return Map.of("completed",rows.stream().filter(row->"COMPLETED".equals(row.get("state"))).count(),
            "expired",rows.stream().filter(row->"EXPIRED".equals(row.get("state"))).count(),
            "empty",rows.isEmpty(),"points",points);
        StringBuilder output=new StringBuilder("知识点,实测次数,正确次数,薄弱点\r\n");
        for(var point:points) output.append(csvText(point.get("name").toString())).append(',')
            .append(point.get("observed")).append(',').append(point.get("correct")).append(',')
            .append(point.get("weak")).append("\r\n");
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=course-analytics.csv")
            .contentType(new MediaType("text","csv",StandardCharsets.UTF_8)).body(output.toString());
    }

    record LessonTags(List<Long> points) {}

    @PutMapping("/courses/{course}/lessons/{lesson}/knowledge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @org.springframework.transaction.annotation.Transactional
    void linkLesson(@PathVariable long course,@PathVariable long lesson,@RequestBody LessonTags input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        var actor=identity.requireWrite(token,csrf).account();
        if(!actor.role().equals("TEACHER")) throw failure(403);
        if(db.queryForList("""
            SELECT l.id FROM lesson l JOIN course c ON c.id=l.course_id
            JOIN course_member m ON m.course_id=c.id AND m.user_id=? AND m.active
            WHERE c.id=? AND l.id=? AND c.state<>'ARCHIVED' AND l.state<>'ARCHIVED' FOR UPDATE
            """,actor.id(),course,lesson).isEmpty()) throw failure(404);
        if(input.points()==null || input.points().size()>30 ||
            !new HashSet<>(db.queryForList("SELECT id FROM knowledge_point WHERE course_id=?",Long.class,course))
                .containsAll(input.points())) throw failure(422);
        db.update("DELETE FROM lesson_knowledge WHERE lesson_id=?",lesson);
        for(long point:new TreeSet<>(input.points())) db.update("INSERT INTO lesson_knowledge VALUES (?,?)",lesson,point);
    }


    record ExposureEvent(String action) {}

    @PutMapping("/recommendations/exposures/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledge(@PathVariable String id,@RequestBody ExposureEvent input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        var actor=identity.requireWrite(token,csrf).account();
        if(!actor.role().equals("STUDENT")) throw failure(403);
        if(!id.matches("[a-f0-9-]{36}") || input.action()==null ||
            !Set.of("SHOWN","CLICKED").contains(input.action())) throw failure(422);
        String sql=input.action().equals("SHOWN")?
            "UPDATE recommendation_exposure SET shown_at=COALESCE(shown_at,UTC_TIMESTAMP(3))":
            "UPDATE recommendation_exposure SET shown_at=COALESCE(shown_at,UTC_TIMESTAMP(3)), clicked_at=COALESCE(clicked_at,UTC_TIMESTAMP(3))";
        if(db.update(sql+" WHERE id=? AND user_id=?",id,actor.id())==0 &&
            db.queryForList("SELECT id FROM recommendation_exposure WHERE id=? AND user_id=?",id,actor.id()).isEmpty())
            throw failure(404);
    }

    @GetMapping("/recommendations")
    @org.springframework.transaction.annotation.Transactional
    Map<String,Object> recommendations(@CookieValue(name="learnapex_session",required=false) String token) {
        var actor=identity.requireSession(token).account();
        if(!actor.role().equals("STUDENT")) throw failure(403);
        var batches=db.queryForList("SELECT id,version,result FROM recommendation_batch WHERE state='READY' ORDER BY id DESC LIMIT 1");
        JsonNode model=batches.isEmpty()?json.createObjectNode():read(batches.get(0).get("result").toString());
        JsonNode scores=salt.isBlank()?json.createObjectNode():model.path("scores").path(alias(actor.id()));
        double maxUser=0,maxItem=0;
        for(var score:scores) { maxUser=Math.max(maxUser,score.path("userCf").asDouble()); maxItem=Math.max(maxItem,score.path("itemCf").asDouble()); }
        var recent=db.queryForList("""
            SELECT a.report,b.course_id FROM assessment_attempt a JOIN assessment_build b ON b.id=a.plan_id
            JOIN course c ON c.id=b.course_id
            WHERE a.user_id=? AND a.state IN ('COMPLETED','EXPIRED') AND c.state='PUBLISHED'
            ORDER BY a.id DESC
            """,actor.id());
        var weakPoints=new ArrayList<Map<String,Object>>();
        var weakCourses=new HashSet<String>();
        Set<String> seen=new HashSet<>();
        for(var row:recent) {
            String course=row.get("course_id").toString();
            if(!seen.add(course)) continue;
            for(var tag:read(row.get("report").toString())) {
                if(!weak(tag.path("observed").asInt(),tag.path("correct").asInt())) continue;
                weakCourses.add(course);
                weakPoints.add(Map.of("id",tag.path("id").asText(),"name",tag.path("name").asText(),"courseId",course));
            }
        }
        var tracked=db.queryForList("""
            SELECT CAST(k.id AS CHAR) id,k.name,CAST(k.course_id AS CHAR) courseId,m.probability
            FROM knowledge_mastery m JOIN knowledge_point k ON k.id=m.knowledge_id
            JOIN course c ON c.id=k.course_id
            WHERE m.user_id=? AND m.evidence_count>=2 AND m.probability<0.60 AND c.state='PUBLISHED'
            ORDER BY m.probability,k.id
            """,actor.id());
        var strongest=new HashMap<String,Map<String,Object>>();
        for(var point:tracked) {
            String course=point.get("courseId").toString();
            strongest.putIfAbsent(course,point);
            weakCourses.add(course);
            if(weakPoints.stream().noneMatch(old->old.get("id").equals(point.get("id")))) weakPoints.add(point);
        }

        var candidates=db.queryForList("""
            SELECT CAST(c.id AS CHAR) id,c.title,
                (SELECT COUNT(DISTINCT e.user_id) FROM learning_event e JOIN lesson l ON l.id=e.lesson_id
                 WHERE l.course_id=c.id AND e.occurred_at>=UTC_TIMESTAMP()-INTERVAL 7 DAY) AS popularity
            FROM course c WHERE c.state='PUBLISHED' AND EXISTS(
                SELECT 1 FROM lesson l LEFT JOIN lesson_progress p ON p.lesson_id=l.id AND p.user_id=?
                WHERE l.course_id=c.id AND l.state='PUBLISHED' AND COALESCE(p.progress,0)<100)
            """,actor.id());
        for(var candidate:candidates) {
            String id=candidate.get("id").toString();
            JsonNode cf=scores.path(id);
            double u=maxUser==0?0:cf.path("userCf").asDouble()/maxUser;
            double i=maxItem==0?0:cf.path("itemCf").asDouble()/maxItem;
            boolean weak=weakCourses.contains(id);
            var trackedPoint=strongest.get(id);
            double deficit=trackedPoint==null?0:1-((Number)trackedPoint.get("probability")).doubleValue();
            candidate.put("score",.30*u+.30*i+(weak?.20:0)+.20*deficit);
            candidate.put("reason",trackedPoint!=null?"巩固薄弱知识点："+trackedPoint.get("name"):weak?"复习诊断中的薄弱知识点":u+i>0?"相似学习者和课程的学习记录":"近期参与人数");
        }
        candidates.sort(Comparator.<Map<String,Object>>comparingDouble(item->((Number)item.get("score")).doubleValue()).reversed()
            .thenComparing(Comparator.comparingLong((Map<String,Object> item)->((Number)item.get("popularity")).longValue()).reversed())
            .thenComparingLong(item->Long.parseLong(item.get("id").toString())));
        var resources=new ArrayList<Map<String,Object>>();
        for(String course:new TreeSet<>(weakCourses)) {
            List<Object> params=new ArrayList<>();
            var ids=weakPoints.stream().filter(point->point.get("courseId").equals(course)).map(point->point.get("id")).toList();
            params.addAll(ids);
            params.add(course);
            String marks=String.join(",",Collections.nCopies(ids.size(),"?"));
            resources.addAll(db.queryForList("""
            SELECT CAST(r.id AS CHAR) id,r.title,r.url,CAST(l.course_id AS CHAR) courseId,
                (SELECT COUNT(*) FROM lesson_knowledge k WHERE k.lesson_id=l.id AND k.knowledge_id IN ("""
                    +marks+")) AS matches "+"""
            FROM resource r JOIN lesson l ON l.id=r.lesson_id
            WHERE r.state='PUBLISHED' AND l.state='PUBLISHED' AND l.course_id=?
            ORDER BY matches DESC,r.id LIMIT 5
            """,params.toArray()));
        }
        var visible=candidates.stream().limit(10).toList();
        String version=batches.isEmpty()?"live-popular":batches.get(0).get("version").toString();
        Object batch=batches.isEmpty()?null:batches.get(0).get("id");
        int rank=0;
        for(var item:visible) {
            String exposure=UUID.randomUUID().toString();
            db.update("""
                INSERT INTO recommendation_exposure(id,user_id,course_id,rank_no,model_version,model_batch_id,reason,issued_at)
                VALUES (?,?,?,?,?,?,?,UTC_TIMESTAMP(3))
                """,exposure,actor.id(),item.get("id"),++rank,version,batch,item.get("reason"));
            item.put("exposureId",exposure);
        }
        return Map.of("courses",visible,"weakPoints",weakPoints,
            "resources",resources,"version",batches.isEmpty()?"live-popular":batches.get(0).get("version"));
    }

    @PostMapping("/admin/recommendations/train")
    Map<String,Object> trainNow(@CookieValue(name="learnapex_session",required=false) String token,
            @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        if(!identity.requireWrite(token,csrf).account().role().equals("ADMIN")) throw failure(403);
        return train();
    }

    @Scheduled(cron="0 0 2 * * *",zone="Asia/Shanghai")
    void nightly() { if(!salt.isBlank()) train(); }

    private synchronized Map<String,Object> train() {
        if(salt.length()<24) throw failure(503);
        var events=db.queryForList("""
            SELECT p.user_id,CAST(l.course_id AS CHAR) course,MAX(p.progress) progress
            FROM lesson_progress p JOIN lesson l ON l.id=p.lesson_id JOIN course c ON c.id=l.course_id
            JOIN app_user u ON u.id=p.user_id
            WHERE p.last_at>=UTC_TIMESTAMP()-INTERVAL 90 DAY AND l.state='PUBLISHED'
                AND c.state='PUBLISHED' AND u.status='ACTIVE' AND u.role='STUDENT'
            GROUP BY p.user_id,l.course_id ORDER BY p.user_id,l.course_id LIMIT 5001
            """);
        for(var event:events) event.put("user",alias(((Number)event.remove("user_id")).longValue()));
        String digest,snapshot;
        try {
            snapshot=json.writeValueAsString(events);
            digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(snapshot.getBytes(StandardCharsets.UTF_8)));
        } catch(Exception ex) { throw new IllegalStateException(ex); }
        try {
            if(events.size()>5000) throw new IllegalArgumentException("Snapshot exceeds 5000 interactions");
            var response=python.post().uri("/internal/recommend/train").body(events).retrieve().body(String.class);
            var parsed=read(response);
            if(!"cf-1".equals(parsed.path("version").asText()) || !parsed.path("scores").isObject()
                || !parsed.path("popular").isObject()) throw new IllegalArgumentException("Invalid recommendation result");
            db.update("INSERT INTO recommendation_batch(state,input_digest,input_snapshot,version,result) VALUES ('READY',?,?,?,?)",
                digest,snapshot,parsed.path("version").asText(),response);
            return Map.of("state","READY","inputDigest",digest);
        } catch(RuntimeException ex) {
            db.update("INSERT INTO recommendation_batch(state,input_digest,input_snapshot,failure) VALUES ('FAILED',?,?,?)",digest,snapshot,ex.getClass().getSimpleName());
            return Map.of("state","FAILED","inputDigest",digest);
        }
    }

    private String alias(long id) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(Long.toString(id).getBytes(StandardCharsets.UTF_8)));
        } catch(GeneralSecurityException ex) { throw new IllegalStateException(ex); }
    }

    private JsonNode read(String data) {
        try { return json.readTree(data); } catch(Exception ex) { throw new IllegalArgumentException("Malformed JSON"); }
    }

    private static String csvText(String value) {
        if(value.stripLeading().matches("(?s)^[=+@-].*")) value="'"+value;
        return "\""+value.replace("\"","\"\"")+"\"";
    }

    private static boolean weak(int observed,int correct) { return observed>=2 && correct*5<observed*3; }
    private static class Stat {
        private final String name;
        private int observed,correct;
        Stat(String name) { this.name=name; }
    }
    private static ResponseStatusException failure(int code) { return new ResponseStatusException(HttpStatus.valueOf(code)); }
}
