package edu.learnapex;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Statement;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/courses/{course}/bank")
class BankController {
    private final JdbcTemplate db;
    private final IdentityController identity;
    private final ObjectMapper json;

    BankController(JdbcTemplate db, IdentityController identity, ObjectMapper json) {
        this.db = db;
        this.identity = identity;
        this.json = json;
    }

    record Point(String code, String name, String description) {}
    record Question(String type, String stem, List<String> options, List<Integer> answer,
                    String explanation, Integer difficulty, List<List<Long>> combinations) {}
    record Decision(Boolean approved, String note) {}

    @GetMapping
    Map<String,Object> bank(@PathVariable long course,
        @CookieValue(name="learnapex_session",required=false) String token) {
        authorize(course, identity.requireSession(token).account(), false);
        var points = db.queryForList("SELECT id,code,name,description FROM knowledge_point WHERE course_id=? ORDER BY code", course);
        var versions = db.queryForList("""
            SELECT v.id,v.question_id,v.version,v.type,v.stem,v.options,v.answer,v.explanation,v.difficulty,v.state,
                   v.author_id,v.reviewer_id,v.review_note,v.reviewed_at,
                   COALESCE(q.active_version_id=v.id,FALSE) AS active
            FROM question q JOIN question_version v ON v.question_id=q.id
            WHERE q.course_id=? ORDER BY q.id DESC,v.version DESC
            """, course);
        for (var version : versions) {
            var groups = new LinkedHashMap<Integer,List<String>>();
            db.query("""
                SELECT c.ordinal,i.knowledge_id FROM question_combo c JOIN question_combo_item i ON i.combo_id=c.id
                WHERE c.question_version_id=? ORDER BY c.ordinal,i.knowledge_id
                """, row -> {
                    groups.computeIfAbsent(row.getInt(1), ignored -> new ArrayList<>()).add(row.getString(2));
                }, version.get("id"));
            version.put("combinations",groups.values());
            version.put("options",parse(version.get("options").toString()));
            version.put("answer",parse(version.get("answer").toString()));
            version.replaceAll((key, value) -> value != null && (key.equals("id") || key.endsWith("_id"))
                ? value.toString() : value);
        }
        points.forEach(point -> point.put("id",point.get("id").toString()));
        return Map.of("points",points,"versions",versions);
    }

    @PostMapping("/points")
    @Transactional
    Map<String,String> addPoint(@PathVariable long course,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf,@RequestBody Point input) {
        var actor=identity.requireWrite(token,csrf).account();
        authorize(course,actor,true);
        validatePoint(input);
        return Map.of("id",Long.toString(insert("INSERT INTO knowledge_point(course_id,code,name,description) VALUES (?,?,?,?)",
            course,input.code(),input.name().strip(),input.description())));
    }

    @PutMapping("/points/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void editPoint(@PathVariable long course,@PathVariable long id,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf,@RequestBody Point input) {
        authorize(course,identity.requireWrite(token,csrf).account(),true);
        validatePoint(input);
        if(db.update("UPDATE knowledge_point SET code=?,name=?,description=? WHERE id=? AND course_id=?",
            input.code(),input.name().strip(),input.description(),id,course)==0) throw error(404);
    }

    @PostMapping({"/questions","/questions/{question}/versions"})
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Map<String,String> createVersion(@PathVariable long course,@PathVariable(required=false) Long question,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf,@RequestBody Question input) {
        var actor=identity.requireWrite(token,csrf).account();
        authorize(course,actor,true);
        var groups=validateQuestion(course,input);
        if(question==null) question=insert("INSERT INTO question(course_id) VALUES (?)",course);
        else if(db.queryForList("SELECT id FROM question WHERE id=? AND course_id=?",question,course).isEmpty())
            throw error(404);
        int next=db.queryForObject("SELECT COALESCE(MAX(version),0)+1 FROM question_version WHERE question_id=?",
            Integer.class,question);
        long version=insert("""
            INSERT INTO question_version(question_id,version,author_id,type,stem,options,answer,explanation,difficulty)
            VALUES (?,?,?,?,?,?,?,?,?)
            """, question,next,actor.id(),input.type(),input.stem().strip(),
            encode(input.options().stream().map(String::strip).toList()),
            encode(new TreeSet<>(input.answer())),input.explanation(),input.difficulty());
        int ordinal=0;
        for(var group:groups) {
            long combo=insert("INSERT INTO question_combo(question_version_id,ordinal) VALUES (?,?)",version,++ordinal);
            for(long point:group) db.update("INSERT INTO question_combo_item(combo_id,knowledge_id) VALUES (?,?)",combo,point);
        }
        return Map.of("id",Long.toString(version),"questionId",Long.toString(question));
    }

    @PostMapping("/versions/{version}/{action:submit|review|publish}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void transition(@PathVariable long course,@PathVariable long version,@PathVariable String action,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf,@RequestBody(required=false) Decision decision) {
        var actor=identity.requireWrite(token,csrf).account();
        authorize(course,actor,true);
        var rows=db.queryForList("""
            SELECT v.state,v.author_id,v.question_id,v.version,a.version AS active_no
            FROM question_version v JOIN question q ON q.id=v.question_id
            LEFT JOIN question_version a ON a.id=q.active_version_id WHERE v.id=? AND q.course_id=?
            """,version,course);
        if(rows.isEmpty()) throw error(404);
        var row=rows.get(0);
        var state=row.get("state");
        boolean author=((Number)row.get("author_id")).longValue()==actor.id();
        switch(action) {
            case "submit" -> {
                if(!author) throw error(403);
                if(!state.equals("DRAFT")) throw error(409);
                db.update("UPDATE question_version SET state='PENDING' WHERE id=?",version);
            }
            case "review" -> {
                if(author) throw error(403);
                if(!state.equals("PENDING")) throw error(409);
                if(decision==null || decision.approved()==null || !text(decision.note(),2000)) throw error(422);
                db.update("""
                    UPDATE question_version SET state=?,reviewer_id=?,review_note=?,reviewed_at=UTC_TIMESTAMP(3) WHERE id=?
                    """,decision.approved()?"APPROVED":"REJECTED",actor.id(),decision.note().strip(),version);
            }
            case "publish" -> {
                if(!state.equals("APPROVED")) throw error(409);
                if(row.get("active_no") instanceof Number active &&
                    active.intValue()>=((Number)row.get("version")).intValue()) throw error(409);
                db.update("UPDATE question_version SET state='PUBLISHED' WHERE id=?",version);
                db.update("UPDATE question SET active_version_id=? WHERE id=?",version,row.get("question_id"));
            }
            default -> throw error(404);
        }
    }

    @PutMapping("/reviewers")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void assignReviewer(@PathVariable long course,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf,@RequestBody Reviewer input) {
        var actor=identity.requireWrite(token,csrf).account();
        if(!actor.role().equals("ADMIN")) throw error(403);
        var courses=db.queryForList("SELECT state FROM course WHERE id=? FOR UPDATE",course);
        if(courses.isEmpty()) throw error(404);
        if(courses.get(0).get("state").equals("ARCHIVED")) throw error(409);
        if(!text(input.username(),64)) throw error(422);
        var users=db.queryForList("SELECT id FROM app_user WHERE username=? AND role='TEACHER' AND status='ACTIVE'",
            input.username().strip());
        if(users.isEmpty()) throw error(404);
        db.update("""
            INSERT INTO course_member(course_id,user_id,active) VALUES (?,?,TRUE)
            ON DUPLICATE KEY UPDATE active=TRUE
            """,course,users.get(0).get("id"));
    }

    record Reviewer(String username) {}


    private void authorize(long course,IdentityController.Account actor,boolean write) {
        if(write ? !actor.role().equals("TEACHER") : !Set.of("TEACHER","ADMIN").contains(actor.role())) throw error(403);
        var rows=db.queryForList("""
            SELECT c.state FROM course c WHERE c.id=? AND (?='ADMIN' OR EXISTS
                (SELECT 1 FROM course_member m WHERE m.course_id=c.id AND m.user_id=? AND m.active))
            """+(write?" FOR UPDATE":""),course,actor.role(),actor.id());
        if(rows.isEmpty()) throw error(404);
        if(write && rows.get(0).get("state").equals("ARCHIVED")) throw error(409);
    }

    private void validatePoint(Point input) {
        if(input.code()==null || !input.code().matches("[A-Za-z0-9_-]{1,64}") || !text(input.name(),120)
            || input.description()==null || input.description().length()>2000) throw error(422);
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void duplicate() {}

    private Set<Set<Long>> validateQuestion(long course,Question input) {
        if(input.type()==null || !Set.of("SINGLE","MULTIPLE","JUDGMENT").contains(input.type())
           || !text(input.stem(),12000) || input.explanation()==null || input.explanation().length()>12000
           || input.difficulty()==null || input.difficulty()<1 || input.difficulty()>5
           || input.options()==null || input.options().size()<2 || input.options().size()>10
           || input.options().stream().anyMatch(option -> !text(option,500))
           || input.options().stream().map(String::strip).distinct().count()!=input.options().size()
           || input.answer()==null || input.answer().stream().anyMatch(index -> index==null || index<0 || index>=input.options().size())
           || new HashSet<>(input.answer()).size()!=input.answer().size()
           || (input.type().equals("MULTIPLE") ? input.answer().size()<2 : input.answer().size()!=1)
           || (input.type().equals("JUDGMENT") && !input.options().equals(List.of("正确","错误")))
           || input.combinations()==null || input.combinations().isEmpty() || input.combinations().size()>20)
            throw error(422);
        var valid=new HashSet<>(db.queryForList("SELECT id FROM knowledge_point WHERE course_id=?",Long.class,course));
        Set<Set<Long>> groups=new LinkedHashSet<>();
        for(var group:input.combinations()) {
            if(group==null || group.isEmpty() || group.size()>20 || !valid.containsAll(group)
                || new HashSet<>(group).size()!=group.size() || !groups.add(new TreeSet<>(group))) throw error(422);
        }
        return groups;
    }

    private static boolean text(String value,int max) {
        return value!=null && !value.isBlank() && value.length()<=max;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch(JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    private Object parse(String value) {
        try { return json.readTree(value); }
        catch(JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    private long insert(String sql,Object... values) {
        var key=new GeneratedKeyHolder();
        db.update(connection -> {
            var statement=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            for(int index=0;index<values.length;index++) statement.setObject(index+1,values[index]);
            return statement;
        },key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    private static ResponseStatusException error(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
