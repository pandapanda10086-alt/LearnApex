package edu.learnapex;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/notifications")
class NotificationController {
    private final IdentityController identity;
    private final JdbcTemplate db;

    NotificationController(IdentityController identity,JdbcTemplate db) {
        this.identity=identity; this.db=db;
    }

    @GetMapping
    @Transactional
    List<Map<String,Object>> list(@CookieValue(name="learnapex_session",required=false) String token) {
        var actor=identity.requireSession(token).account();
        if(actor.role().equals("STUDENT")) {
            db.update("""
                INSERT INTO notification(user_id,event_key,title)
                SELECT ?,CONCAT('assessment:',a.id),CONCAT('测评已发布 · ',a.title)
                FROM assessment_build a JOIN course c ON c.id=a.course_id
                JOIN course_member m ON m.course_id=c.id AND m.user_id=? AND m.active
                WHERE a.state='PUBLISHED' AND c.state='PUBLISHED'
                ON DUPLICATE KEY UPDATE event_key=event_key
                """,actor.id(),actor.id());
            db.update("""
                INSERT INTO notification(user_id,event_key,title)
                SELECT ?,CONCAT('review:',r.version_id,':',DATE_FORMAT(r.due_at,'%Y%m%d%H%i%s%f')),'错题复习已到期'
                FROM review_card r JOIN question_version v ON v.id=r.version_id
                JOIN question q ON q.id=v.question_id JOIN course c ON c.id=q.course_id
                WHERE r.user_id=? AND r.due_at<=UTC_TIMESTAMP(3) AND c.state='PUBLISHED'
                ON DUPLICATE KEY UPDATE event_key=event_key
                """,actor.id(),actor.id());
        } else if(actor.role().equals("TEACHER")) {
            db.update("""
                INSERT INTO notification(user_id,event_key,title)
                SELECT ?,CONCAT('question:',v.id),CONCAT('题目审核结果 · ',IF(v.state='REJECTED','退回','通过'))
                FROM question_version v JOIN question q ON q.id=v.question_id
                JOIN course_member m ON m.course_id=q.course_id AND m.user_id=? AND m.active
                WHERE v.author_id=? AND v.state IN ('APPROVED','REJECTED','PUBLISHED')
                ON DUPLICATE KEY UPDATE event_key=event_key
                """,actor.id(),actor.id(),actor.id());
        }
        return db.queryForList("""
            SELECT CAST(id AS CHAR) id,title,read_at,created_at FROM notification
            WHERE user_id=? ORDER BY id DESC LIMIT 100
            """,actor.id());
    }

    @PutMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@PathVariable long id,@CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        long user=identity.requireWrite(token,csrf).account().id();
        if(db.update("UPDATE notification SET read_at=COALESCE(read_at,UTC_TIMESTAMP(3)) WHERE id=? AND user_id=?",
            id,user)==0 && db.queryForList("SELECT id FROM notification WHERE id=? AND user_id=?",id,user).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
