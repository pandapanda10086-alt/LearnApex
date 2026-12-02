package edu.learnapex;

import java.net.URI;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class CourseController {
    private final JdbcTemplate db;
    private final IdentityController identity;

    CourseController(JdbcTemplate db, IdentityController identity) {
        this.db = db;
        this.identity = identity;
    }

    record Content(String title, String description, String url) {}
    record Event(String eventId, Long lessonId, Integer progress) {}

    @GetMapping("/courses")
    List<Map<String, Object>> list(@CookieValue(name="learnapex_session", required=false) String token,
           @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="1") int page,
           @RequestParam(defaultValue="20") int size) {
        var actor = identity.requireSession(token).account();
        if (page < 1 || size < 1 || size > 100 || q.length() > 120) throw error(422);
        return db.queryForList("""
            SELECT c.id,c.title,c.description,c.state FROM course c
            WHERE (LOCATE(?, c.title)>0 OR LOCATE(?, c.description)>0)
                AND """ + " (" + visibility() + ") ORDER BY c.id DESC LIMIT ? OFFSET ?",
            q, q, actor.role(), actor.role(), actor.role(), actor.id(), size, ((long)page-1)*size)
            .stream().map(this::stringId).toList();
    }

    @GetMapping("/courses/{id}")
    Map<String, Object> detail(@CookieValue(name="learnapex_session", required=false) String token,
                                @PathVariable long id) {
        var actor = identity.requireSession(token).account();
        var rows = db.queryForList("SELECT c.id,c.title,c.description,c.state FROM course c WHERE c.id=? AND ("
            + visibility() + ")", id, actor.role(), actor.role(), actor.role(), actor.id());
        if (rows.isEmpty()) throw error(404);
        var course = stringId(rows.get(0));
        boolean student = actor.role().equals("STUDENT");
        var lessons = db.queryForList("""
            SELECT l.id,l.title,l.body,l.state,COALESCE(p.progress,0) AS progress
            FROM lesson l LEFT JOIN lesson_progress p ON p.lesson_id=l.id AND p.user_id=?
            WHERE l.course_id=? AND (?=FALSE OR l.state='PUBLISHED') ORDER BY l.position,l.id
            """, actor.id(), id, student);
        for (var lesson : lessons) {
            long lessonId = ((Number)lesson.get("id")).longValue();
            lesson.put("resources", db.queryForList("""
                SELECT id,title,url,state,file_name FROM resource WHERE lesson_id=?
                AND (?=FALSE OR state='PUBLISHED') ORDER BY id
                """, lessonId, student).stream().map(this::stringId).toList());
            if(!student) lesson.put("knowledgeIds",db.queryForList(
                "SELECT CAST(knowledge_id AS CHAR) FROM lesson_knowledge WHERE lesson_id=? ORDER BY knowledge_id",
                String.class,lessonId));
            stringId(lesson);
        }
        course.put("lessons", lessons);
        var resume = db.queryForList("""
            SELECT p.lesson_id FROM lesson_progress p JOIN lesson l ON l.id=p.lesson_id
            WHERE p.user_id=? AND l.course_id=? AND l.state='PUBLISHED'
            ORDER BY p.last_at DESC,p.lesson_id DESC LIMIT 1
            """, actor.id(), id);
        course.put("resumeLessonId", resume.isEmpty() ? null : resume.get(0).get("lesson_id").toString());
        return course;
    }

    @PostMapping("/courses")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,String> create(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf, @RequestBody Content input) {
        var actor = identity.requireWrite(token, csrf).account();
        if (!actor.role().equals("TEACHER")) throw error(403);
        long id = insert("INSERT INTO course(title,description) VALUES (?,?)",
            title(input), body(input));
        db.update("INSERT INTO course_member(course_id,user_id) VALUES (?,?)", id, actor.id());
        return Map.of("id", Long.toString(id));
    }

    @PutMapping("/courses/{id}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void edit(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id, @RequestBody Content input) {
        editable(token, csrf, id);
        db.update("UPDATE course SET title=?,description=?,version=version+1 WHERE id=?", title(input), body(input), id);
    }

    @PostMapping("/courses/{id}/{action:publish|archive}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void state(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id, @PathVariable String action) {
        editable(token, csrf, id);
        if (action.equals("publish")) {
            if (count("SELECT COUNT(*) FROM lesson WHERE course_id=? AND state='PUBLISHED'", id)==0) throw error(422);
            db.update("""
                UPDATE course SET state='PUBLISHED',published_at=COALESCE(published_at,UTC_TIMESTAMP(3)),
                version=version+1 WHERE id=? AND state='DRAFT'
                """, id);
        } else {
            db.update("UPDATE course SET state='ARCHIVED',version=version+1 WHERE id=?", id);
        }
    }

    @PostMapping("/courses/{id}/lessons")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,String> createLesson(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id, @RequestBody Content input) {
        editable(token, csrf, id);
        int position = db.queryForObject("SELECT COALESCE(MAX(position),0)+1 FROM lesson WHERE course_id=?", Integer.class,id);
        return Map.of("id",Long.toString(insert("INSERT INTO lesson(course_id,position,title,body) VALUES (?,?,?,?)",
            id,position,title(input),body(input))));
    }

    @PostMapping("/courses/{id}/lessons/{lesson}/{action:publish|archive}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void lessonState(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id,@PathVariable long lesson,@PathVariable String action) {
        editable(token,csrf,id);
        requireLesson(id,lesson);
        db.update("UPDATE lesson SET state=? WHERE id=?", action.equals("publish")?"PUBLISHED":"ARCHIVED",lesson);
    }

    @PutMapping("/courses/{id}/lessons/{lesson}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void editLesson(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id,@PathVariable long lesson,@RequestBody Content input) {
        editable(token,csrf,id);
        requireLesson(id,lesson);
        db.update("UPDATE lesson SET title=?,body=? WHERE id=?",title(input),body(input),lesson);
    }

    @PostMapping("/courses/{id}/lessons/{lesson}/resources")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,String> createResource(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id,@PathVariable long lesson,@RequestBody Content input) {
        editable(token,csrf,id);
        requireLesson(id,lesson);
        return Map.of("id",Long.toString(insert("INSERT INTO resource(lesson_id,title,url) VALUES (?,?,?)",
            lesson,title(input),url(input))));
    }

    @PutMapping("/courses/{id}/lessons/{lesson}/resources/{resource}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void editResource(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id,@PathVariable long lesson,@PathVariable long resource,@RequestBody Content input) {
        editable(token,csrf,id);
        requireResource(id,lesson,resource);
        if(count("SELECT COUNT(*) FROM resource_upload WHERE resource_id=?",resource)>0) {
            db.update("UPDATE resource SET title=? WHERE id=?",title(input),resource);
        } else {
            db.update("UPDATE resource SET title=?,url=? WHERE id=?",title(input),url(input),resource);
        }
    }

    @PostMapping("/courses/{id}/lessons/{lesson}/resources/{resource}/{action:publish|archive}")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resourceState(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,
        @PathVariable long id,@PathVariable long lesson,@PathVariable long resource,@PathVariable String action) {
        editable(token,csrf,id);
        requireResource(id,lesson,resource);
        db.update("UPDATE resource SET state=? WHERE id=?",action.equals("publish")?"PUBLISHED":"ARCHIVED",resource);
    }

    @PostMapping("/learning/events")
    @Transactional
    Map<String,Integer> progress(@CookieValue(name="learnapex_session", required=false) String token,
        @RequestHeader(name="X-CSRF-Token", required=false) String csrf,@RequestBody Event input) {
        var actor=identity.requireWrite(token,csrf).account();
        if (!actor.role().equals("STUDENT")) throw error(403);
        if (input.eventId()==null || !input.eventId().matches("[A-Za-z0-9_-]{1,64}") ||
            input.lessonId()==null || input.progress()==null || input.progress()<0 || input.progress()>100) throw error(422);
        var access=db.queryForList("""
            SELECT c.id FROM course c JOIN lesson l ON l.course_id=c.id
            WHERE l.id=? AND l.state='PUBLISHED' AND c.state='PUBLISHED' FOR SHARE
            """,input.lessonId());
        if(access.isEmpty()) throw error(404);
        // A fresh nonce distinguishes insertion from a duplicate even with differing JDBC row-count settings.
        String nonce=UUID.randomUUID().toString();
        db.update("""
            INSERT INTO learning_event(user_id,event_key,lesson_id,progress,receipt) VALUES (?,?,?,?,?)
            ON DUPLICATE KEY UPDATE event_key=event_key
            """,actor.id(),input.eventId(),input.lessonId(),input.progress(),nonce);
        var event=db.queryForMap("""
            SELECT lesson_id,progress,receipt FROM learning_event WHERE user_id=? AND event_key=? FOR UPDATE
            """,actor.id(),input.eventId());
        if (((Number)event.get("lesson_id")).longValue()!=input.lessonId() ||
            ((Number)event.get("progress")).intValue()!=input.progress()) throw error(409);
        if (nonce.equals(event.get("receipt"))) {
            db.update("""
                INSERT INTO lesson_progress(user_id,lesson_id,progress,last_at) VALUES (?,?,?,UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE progress=GREATEST(progress,?),last_at=UTC_TIMESTAMP(3)
                """,actor.id(),input.lessonId(),input.progress(),input.progress());
        }
        if(nonce.equals(event.get("receipt")) && input.progress()>0) {
            var exposure=db.queryForList("""
                SELECT id FROM recommendation_exposure WHERE user_id=? AND course_id=?
                    AND clicked_at>=UTC_TIMESTAMP(3)-INTERVAL 7 DAY ORDER BY clicked_at DESC,id DESC LIMIT 1
                """,actor.id(),access.get(0).get("id"));
            if(!exposure.isEmpty()) db.update("""
                UPDATE recommendation_exposure SET started_at=COALESCE(started_at,UTC_TIMESTAMP(3))
                WHERE id=? AND user_id=?
                """,exposure.get(0).get("id"),actor.id());
        }
        int saved=db.queryForObject(
            "SELECT progress FROM lesson_progress WHERE user_id=? AND lesson_id=? FOR UPDATE",
            Integer.class,actor.id(),input.lessonId());
        return Map.of("progress",saved);
    }

    private String visibility() {
        return """
            ?='ADMIN' OR (?='STUDENT' AND c.state='PUBLISHED')
            OR (?='TEACHER' AND EXISTS(SELECT 1 FROM course_member m
                WHERE m.course_id=c.id AND m.user_id=? AND m.active))
            """;
    }

    private void editable(String token,String csrf,long id) {
        var actor=identity.requireWrite(token,csrf).account();
        if(!actor.role().equals("TEACHER")) throw error(403);
        var rows=db.queryForList("""
            SELECT c.state FROM course c JOIN course_member m ON m.course_id=c.id
            WHERE c.id=? AND m.user_id=? AND m.active FOR UPDATE
            """,id,actor.id());
        if(rows.isEmpty()) throw error(404);
        if("ARCHIVED".equals(rows.get(0).get("state"))) throw error(409);
    }

    private void requireLesson(long id,long lesson) {
        if(count("SELECT COUNT(*) FROM lesson WHERE id=? AND course_id=?",lesson,id)==0) throw error(404);
    }

    private void requireResource(long id,long lesson,long resource) {
        requireLesson(id,lesson);
        if(count("SELECT COUNT(*) FROM resource WHERE id=? AND lesson_id=?",resource,lesson)==0) throw error(404);
    }

    private int count(String sql,Object... params) {
        return db.queryForObject(sql,Integer.class,params);
    }

    private long insert(String sql,Object... values) {
        var keys=new GeneratedKeyHolder();
        db.update(connection -> {
            var stmt=connection.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);
            for(int i=0;i<values.length;i++) stmt.setObject(i+1,values[i]);
            return stmt;
        },keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    private Map<String,Object> stringId(Map<String,Object> row) {
        row.put("id",row.get("id").toString());
        return row;
    }

    private String title(Content input) {
        if(input.title()==null || input.title().isBlank() || input.title().length()>120) throw error(422);
        return input.title().strip();
    }

    private String body(Content input) {
        if(input.description()==null || input.description().length()>12000) throw error(422);
        return input.description();
    }

    private String url(Content input) {
        try {
            if(input.url()==null || input.url().length()>2048) throw error(422);
            URI uri=URI.create(input.url());
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null) throw error(422);
            return uri.toASCIIString();
        } catch(IllegalArgumentException ex) {
            throw error(422);
        }
    }

    private static ResponseStatusException error(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
