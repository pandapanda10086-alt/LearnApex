package edu.learnapex;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class MasteryService {
    static final String MODEL = "bkt-1";
    private final JdbcTemplate db;

    MasteryService(JdbcTemplate db) { this.db = db; }

    // Called inside the transaction that accepts each graded attempt.
    void record(long user, long questionVersion, String eventKey, boolean correct) {
        var groups = new LinkedHashMap<Long,Set<Long>>();
        db.query("""
            SELECT c.id,i.knowledge_id FROM question_combo c JOIN question_combo_item i ON i.combo_id=c.id
            WHERE c.question_version_id=? ORDER BY c.ordinal,i.knowledge_id
            """, row -> {
                groups.computeIfAbsent(row.getLong(1), key -> new HashSet<>()).add(row.getLong(2));
            }, questionVersion);
        if (groups.isEmpty()) return;
        var common = new TreeSet<>(groups.values().iterator().next());
        groups.values().forEach(common::retainAll);
        for (long point : common) {
            db.update("""
                INSERT INTO knowledge_mastery(user_id,knowledge_id,model_version)
                VALUES (?,?,?) ON DUPLICATE KEY UPDATE user_id=user_id
                """,user,point,MODEL);
            double prior=db.queryForObject("""
                SELECT probability FROM knowledge_mastery WHERE user_id=? AND knowledge_id=? FOR UPDATE
                """,Double.class,user,point);
            if (!db.queryForList("""
                SELECT event_key FROM mastery_change WHERE user_id=? AND knowledge_id=? AND event_key=? FOR UPDATE
                """,user,point,eventKey).isEmpty()) continue;
            double posterior=update(prior,correct);
            db.update("""
                INSERT INTO mastery_change(user_id,knowledge_id,event_key,correct,before_probability,after_probability,model_version,created_at)
                VALUES (?,?,?,?,?,?,?,UTC_TIMESTAMP(3))
                """,user,point,eventKey,correct,prior,posterior,MODEL);
            db.update("""
                UPDATE knowledge_mastery SET probability=?, evidence_count=evidence_count+1, updated_at=UTC_TIMESTAMP(3)
                WHERE user_id=? AND knowledge_id=?
                """,posterior,user,point);
        }
    }

    static double update(double prior, boolean correct) {
        double knownLikelihood=correct?.90:.10;
        double unknownLikelihood=correct?.20:.80;
        double posterior=prior*knownLikelihood/(prior*knownLikelihood+(1-prior)*unknownLikelihood);
        return posterior+(1-posterior)*.10;
    }

    void enqueue(long user,long version) {
        db.update("""
            INSERT INTO review_card(user_id,version_id,due_at) VALUES (?,?,UTC_TIMESTAMP(3))
            ON DUPLICATE KEY UPDATE user_id=user_id
            """,user,version);
    }

    List<java.util.Map<String,Object>> states(long user,long course) {
        return db.queryForList("""
            SELECT CAST(k.id AS CHAR) id,k.name,m.probability,COALESCE(m.evidence_count,0) AS evidence,
                m.model_version,m.updated_at,COALESCE(x.exposures,0) AS exposures
            FROM knowledge_point k LEFT JOIN knowledge_mastery m ON m.knowledge_id=k.id AND m.user_id=?
            LEFT JOIN (
                SELECT lk.knowledge_id,COUNT(*) AS exposures FROM learning_event e
                JOIN lesson_knowledge lk ON lk.lesson_id=e.lesson_id WHERE e.user_id=? GROUP BY lk.knowledge_id
            ) x ON x.knowledge_id=k.id WHERE k.course_id=? ORDER BY k.id
            """,user,user,course);
    }
}
