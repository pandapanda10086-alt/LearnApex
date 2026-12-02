package edu.learnapex;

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
@RequestMapping("/api/v1")
class ReviewController {
    private final JdbcTemplate db;
    private final IdentityController identity;
    private final MasteryService mastery;
    private final ObjectMapper json;

    ReviewController(JdbcTemplate db,IdentityController identity,MasteryService mastery,ObjectMapper json) {
        this.db=db; this.identity=identity; this.mastery=mastery; this.json=json;
    }

    record Feedback(List<Integer> selection) {}

    @GetMapping("/courses/{course}/mastery")
    Map<String,Object> states(@PathVariable long course,
        @CookieValue(name="learnapex_session",required=false) String token) {
        long user=student(identity.requireSession(token).account());
        require("SELECT id FROM course WHERE id=? AND state='PUBLISHED'",course);
        return Map.of("points",mastery.states(user,course),"history",db.queryForList("""
            SELECT CAST(h.knowledge_id AS CHAR) point_id,k.name,h.event_key,h.correct,h.before_probability,
                h.after_probability,h.model_version,h.created_at FROM mastery_change h
            JOIN knowledge_point k ON k.id=h.knowledge_id WHERE h.user_id=? AND k.course_id=?
            ORDER BY h.created_at DESC,h.event_key DESC,h.knowledge_id LIMIT 100
            """,user,course));
    }

    @GetMapping("/review/due")
    List<Map<String,Object>> due(@CookieValue(name="learnapex_session",required=false) String token) {
        long user=student(identity.requireSession(token).account());
        return db.queryForList("""
            SELECT CAST(r.version_id AS CHAR) versionId,v.stem,c.title AS course,r.due_at
            FROM review_card r JOIN question_version v ON v.id=r.version_id
            JOIN question q ON q.id=v.question_id JOIN course c ON c.id=q.course_id
            WHERE r.user_id=? AND r.due_at<=UTC_TIMESTAMP(3) AND c.state='PUBLISHED'
            ORDER BY r.due_at,r.version_id LIMIT 100
            """,user);
    }

    @PostMapping("/review/cards/{version}/start")
    @Transactional
    Map<String,Object> start(@PathVariable long version,@RequestParam(defaultValue="false") boolean transfer,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        long user=student(identity.requireWrite(token,csrf).account());
        var entry=card(user,version);
        var pending=db.queryForList("""
            SELECT id,shown_version_id FROM review_attempt WHERE user_id=? AND card_version_id=? AND correct IS NULL
            ORDER BY id DESC LIMIT 1 FOR UPDATE
            """,user,version);
        if(!pending.isEmpty()) return exercise(pending.get(0).get("id"),pending.get(0).get("shown_version_id"),version);
        if (!truth(entry.get("is_due"))) throw fail(409,"尚未到复习时间");
        long shown=version;
        if(transfer) {
            var candidates=db.queryForList("""
                SELECT DISTINCT v.id FROM question_version original
                JOIN question source ON source.id=original.question_id
                JOIN question candidate ON candidate.course_id=source.course_id AND candidate.id<>source.id
                JOIN question_version v ON v.id=candidate.active_version_id AND v.state='PUBLISHED'
                JOIN question_combo o ON o.question_version_id=original.id
                JOIN question_combo_item oi ON oi.combo_id=o.id
                JOIN question_combo vc ON vc.question_version_id=v.id
                JOIN question_combo_item vi ON vi.combo_id=vc.id AND vi.knowledge_id=oi.knowledge_id
                WHERE original.id=? ORDER BY v.id LIMIT 1
                """,version);
            if(candidates.isEmpty()) throw fail(422,"没有可用的同知识点新题");
            shown=((Number)candidates.get(0).get("id")).longValue();
        }
        final long question=shown;
        var keys=new GeneratedKeyHolder();
        db.update(connection -> {
            var stmt=connection.prepareStatement("""
                INSERT INTO review_attempt(user_id,card_version_id,shown_version_id) VALUES (?,?,?)
                """,Statement.RETURN_GENERATED_KEYS);
            stmt.setLong(1,user); stmt.setLong(2,version); stmt.setLong(3,question);
            return stmt;
        },keys);
        return exercise(Objects.requireNonNull(keys.getKey()),shown,version);
    }

    @PostMapping("/review/attempts/{attempt}/answer")
    @Transactional
    Map<String,Object> answer(@PathVariable long attempt,@RequestBody Feedback feedback,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        long user=student(identity.requireWrite(token,csrf).account());
        if(feedback.selection()==null || feedback.selection().isEmpty() || feedback.selection().size()>10 ||
           feedback.selection().stream().anyMatch(Objects::isNull) ||
           new HashSet<>(feedback.selection()).size()!=feedback.selection().size()) throw fail(422,"选项无效");
        var ref=require("SELECT card_version_id FROM review_attempt WHERE id=? AND user_id=?",attempt,user);
        long version=((Number)ref.get("card_version_id")).longValue();
        var card=card(user,version);
        var row=require("SELECT * FROM review_attempt WHERE id=? AND user_id=? FOR UPDATE",attempt,user);
        String selected=new TreeSet<>(feedback.selection()).toString();
        var question=require("SELECT type,options,answer,explanation FROM question_version WHERE id=?",row.get("shown_version_id"));
        if(row.get("correct")!=null) {
            if(!read(row.get("selection")).equals(read(selected))) throw fail(409,"该作答已提交");
            return outcome(row,question);
        }
        int limit=read(question.get("options")).size();
        if(feedback.selection().stream().anyMatch(index->index<0 || index>=limit) ||
           (!"MULTIPLE".equals(question.get("type")) && feedback.selection().size()!=1)) throw fail(422,"选项无效");
        boolean correct=read(question.get("answer")).equals(read(selected));
        int repetitions=((Number)card.get("repetitions")).intValue();
        int interval=((Number)card.get("interval_days")).intValue();
        double ease=((Number)card.get("ease")).doubleValue();
        // Map objective grading to SM-2 grades: correct=4, incorrect=2.
        int grade=correct?4:2;
        int gap=5-grade;
        int next=correct?(repetitions==0?1:repetitions==1?6:Math.min(3650,(int)Math.round(interval*ease))):1;
        double nextEase=Math.max(1.3,ease+.1-gap*(.08+gap*.02));
        mastery.record(user,((Number)row.get("shown_version_id")).longValue(),"review:"+attempt,correct);
        db.update("""
            UPDATE review_card SET repetitions=?,interval_days=?,ease=?,due_at=TIMESTAMPADD(DAY,?,UTC_TIMESTAMP(3))
            WHERE user_id=? AND version_id=?
            """,correct?repetitions+1:0,next,nextEase,next,user,version);
        db.update("""
            UPDATE review_attempt a JOIN review_card c ON c.user_id=a.user_id AND c.version_id=a.card_version_id
            SET a.selection=?,a.correct=?,a.due_after=c.due_at WHERE a.id=?
            """,selected,correct,attempt);
        return outcome(require("SELECT * FROM review_attempt WHERE id=?",attempt),question);
    }

    private Map<String,Object> outcome(Map<String,Object> row,Map<String,Object> question) {
        return Map.of("correct",row.get("correct"),"dueAt",row.get("due_after"),
            "answer",read(question.get("answer")),"explanation",question.get("explanation"));
    }

    private Map<String,Object> exercise(Object id,Object shown,long original) {
        var question=require("SELECT stem,type,options FROM question_version WHERE id=?",shown);
        question.put("options",read(question.get("options")));
        question.put("attemptId",id.toString());
        question.put("transfer",Long.parseLong(shown.toString())!=original);
        return question;
    }

    private Map<String,Object> card(long user,long version) {
        return require("""
            SELECT r.*,r.due_at<=UTC_TIMESTAMP(3) AS is_due FROM review_card r JOIN question_version v ON v.id=r.version_id
            JOIN question q ON q.id=v.question_id JOIN course c ON c.id=q.course_id
            WHERE r.user_id=? AND r.version_id=? AND c.state='PUBLISHED' FOR UPDATE
            """,user,version);
    }

    private Map<String,Object> require(String sql,Object... args) {
        var rows=db.queryForList(sql,args);
        if(rows.isEmpty()) throw fail(404,"记录不可访问");
        return rows.get(0);
    }

    private com.fasterxml.jackson.databind.JsonNode read(Object value) {
        try { return json.readTree(value.toString()); }
        catch(Exception error) { throw new IllegalStateException("Invalid stored question JSON",error); }
    }

    private static boolean truth(Object value) {
        return Boolean.TRUE.equals(value) || (value instanceof Number n && n.intValue()!=0);
    }

    private long student(IdentityController.Account account) {
        if(!"STUDENT".equals(account.role())) throw fail(403,"仅学生可访问");
        return account.id();
    }

    private static ResponseStatusException fail(int status,String reason) {
        return new ResponseStatusException(HttpStatus.valueOf(status),reason);
    }
}
