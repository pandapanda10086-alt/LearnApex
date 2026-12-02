package edu.learnapex;

import java.sql.Statement;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class ClassController {
    private final JdbcTemplate db;
    private final IdentityController auth;

    ClassController(JdbcTemplate db,IdentityController auth) { this.db=db; this.auth=auth; }

    record NewClass(String name,String teacher) {}
    record Member(String username) {}

    @GetMapping("/courses/{course}/classes")
    List<Map<String,Object>> list(@PathVariable long course,
        @CookieValue(name="learnapex_session",required=false) String token) {
        var actor=auth.requireSession(token).account();
        String role=actor.role();
        if(!Set.of("ADMIN","TEACHER").contains(role)) throw error(403);
        if(role.equals("TEACHER")) scope(course,actor.id());
        return db.queryForList("""
            SELECT CAST(l.id AS CHAR) id,l.name,u.username AS teacher FROM learning_class l
            JOIN app_user u ON u.id=l.teacher_id WHERE l.course_id=? AND (?='ADMIN' OR l.teacher_id=?) ORDER BY l.id
            """,course,role,actor.id());
    }

    @PostMapping("/courses/{course}/classes")
    @Transactional
    Map<String,String> create(@PathVariable long course,@RequestBody NewClass input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        admin(auth.requireWrite(token,csrf).account());
        if(input.name()==null || input.name().isBlank() || input.name().length()>120 ||
           input.teacher()==null || input.teacher().isBlank()) throw error(422);
        long teacher=user(input.teacher(),"TEACHER");
        scope(course,teacher);
        var key=new GeneratedKeyHolder();
        db.update(connection->{
            var stmt=connection.prepareStatement("INSERT INTO learning_class(course_id,teacher_id,name) VALUES (?,?,?)",
                Statement.RETURN_GENERATED_KEYS);
            stmt.setLong(1,course); stmt.setLong(2,teacher); stmt.setString(3,input.name().strip()); return stmt;
        },key);
        return Map.of("id",Objects.requireNonNull(key.getKey()).toString());
    }

    @PutMapping("/classes/{id}/students")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void enroll(@PathVariable long id,@RequestBody Member input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        admin(auth.requireWrite(token,csrf).account());
        var group=one("SELECT course_id FROM learning_class WHERE id=? FOR UPDATE",id);
        long student=user(input.username(),"STUDENT");
        db.update("INSERT INTO class_student(class_id,user_id,joined_at) VALUES (?,?,UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE user_id=user_id",id,student);
        db.update("INSERT INTO course_member(course_id,user_id,active) VALUES (?,?,TRUE) ON DUPLICATE KEY UPDATE active=TRUE",
            group.get("course_id"),student);
    }

    @GetMapping("/classes/{id}/analytics")
    Map<String,Object> analytics(@PathVariable long id,@RequestParam(defaultValue="7") int days,
        @CookieValue(name="learnapex_session",required=false) String token) {
        var actor=auth.requireSession(token).account();
        if(!actor.role().equals("TEACHER")) throw error(403);
        if(days<1 || days>90) throw error(422);
        var group=one("SELECT course_id,name FROM learning_class WHERE id=? AND teacher_id=?",id,actor.id());
        Object course=group.get("course_id");
        scope(((Number)course).longValue(),actor.id());
        var roster=db.queryForList("""
            SELECT CAST(s.user_id AS CHAR) id,u.nickname,
                (SELECT COUNT(*) FROM assessment_answer a JOIN assessment_attempt x ON x.id=a.attempt_id
                 JOIN assessment_build b ON b.id=x.plan_id WHERE x.user_id=s.user_id AND b.course_id=?
                    AND a.answered_at>=TIMESTAMPADD(DAY,-?,UTC_TIMESTAMP(3)) AND a.answered_at>=s.joined_at) AS recentAnswers,
                (SELECT COUNT(*) FROM learning_event e JOIN lesson l ON l.id=e.lesson_id
                 WHERE e.user_id=s.user_id AND l.course_id=? AND e.occurred_at>=TIMESTAMPADD(DAY,-?,UTC_TIMESTAMP(3))
                    AND e.occurred_at>=s.joined_at) AS recentEvents
            FROM class_student s JOIN app_user u ON u.id=s.user_id AND u.status='ACTIVE'
            WHERE s.class_id=? ORDER BY s.user_id
            """,course,days,course,days,id);
        var points=db.queryForList("SELECT CAST(id AS CHAR) id,name FROM knowledge_point WHERE course_id=? ORDER BY id",course);
        var measurements=db.queryForList("""
            SELECT CAST(m.user_id AS CHAR) userId,CAST(m.knowledge_id AS CHAR) pointId,m.probability,m.evidence_count
            FROM class_student s JOIN knowledge_mastery m ON m.user_id=s.user_id
            JOIN knowledge_point k ON k.id=m.knowledge_id AND k.course_id=?
            WHERE s.class_id=?
            """,course,id);
        for(var student:roster) {
            var evidence=measurements.stream().filter(row->row.get("userId").equals(student.get("id"))).toList();
            long low=evidence.stream().filter(row->eligible(row)&&probability(row)<.60).count();
            long sufficient=evidence.stream().filter(this::eligible).count();
            var alerts=new ArrayList<String>();
            if(((Number)student.get("recentAnswers")).longValue()+((Number)student.get("recentEvents")).longValue()==0)
                alerts.add("RECENTLY_INACTIVE");
            if(low>0) alerts.add("LOW_MASTERY");
            if(sufficient==0) alerts.add("INSUFFICIENT_EVIDENCE");
            student.put("alerts",alerts);
            student.put("pointsWithEvidence",sufficient);
        }
        for(var point:points) {
            var values=measurements.stream().filter(row->row.get("pointId").equals(point.get("id")) &&
                eligible(row) && roster.stream().anyMatch(student->student.get("id").equals(row.get("userId")))).toList();
            point.put("low",values.stream().filter(row->probability(row)<.60).count());
            point.put("mastered",values.stream().filter(row->probability(row)>=.80).count());
            point.put("developing",values.stream().filter(row->probability(row)>=.60&&probability(row)<.80).count());
            point.put("insufficient",roster.size()-values.size());
        }
        return Map.of("name",group.get("name"),"days",days,"minimumEvidence",2,"lowThreshold",.60,
            "students",roster,"points",points);
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void duplicate() {}

    private boolean eligible(Map<String,Object> row) {return ((Number)row.get("evidence_count")).intValue()>=2;}
    private double probability(Map<String,Object> row) {return ((Number)row.get("probability")).doubleValue();}
    private void scope(long course,long teacher) {
        one("SELECT course_id FROM course_member WHERE course_id=? AND user_id=? AND active",course,teacher);
    }
    private long user(String username,String role) {
        if(username==null || username.isBlank() || username.length()>64) throw error(422);
        return ((Number)one("SELECT id FROM app_user WHERE username=? AND role=? AND status='ACTIVE'",username.strip(),role)
            .get("id")).longValue();
    }
    private void admin(IdentityController.Account actor) {if(!actor.role().equals("ADMIN")) throw error(403);}
    private Map<String,Object> one(String sql,Object... args) {
        var rows=db.queryForList(sql,args);
        if(rows.isEmpty()) throw error(404);
        return rows.get(0);
    }
    private static ResponseStatusException error(int code) {return new ResponseStatusException(HttpStatus.valueOf(code));}
}
