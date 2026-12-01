package edu.learnapex;


import java.util.Set;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;


@Configuration
@Profile("demo")

class DemoAccess {
    private final JdbcTemplate database;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();

    DemoAccess(JdbcTemplate database) {
        this.database = database;
    }

    @Bean
    ApplicationRunner seedDemo(TransactionTemplate transactions) {
        return args -> {
            String password = System.getenv("DEMO_PASSWORD");
            if (password == null || password.length() < 12 ||
                password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
                throw new IllegalStateException("DEMO_PASSWORD must have at least 12 characters and at most 72 UTF-8 bytes");
            }
            transactions.executeWithoutResult(status -> {
                for (String role : Set.of("STUDENT", "TEACHER", "ADMIN")) {
                    database.update("""
                        INSERT INTO app_user (username,password_hash,nickname,role)
                        VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE id=id
                        """, "demo_" + role.toLowerCase(java.util.Locale.ROOT), passwords.encode(password), role, role);
                }
                database.update("INSERT INTO app_user(username,password_hash,nickname,role) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE id=id",
                    "demo_reviewer", passwords.encode(password), "REVIEWER", "TEACHER");
                database.update("""
                    INSERT INTO course (id,title,description,state,published_at)
                    VALUES (1001,'集合与关系','LearnApex 演示课程','PUBLISHED',UTC_TIMESTAMP(3)),
                           (1002,'集合练习草稿','用于验证课程授权','DRAFT',NULL)
                    ON DUPLICATE KEY UPDATE id=id
                    """);
                database.update("""
                    INSERT INTO lesson (course_id,position,title,body,state)
                    VALUES (1001,1,'集合包含','判断一个集合是否包含另一个集合。','PUBLISHED')
                    ON DUPLICATE KEY UPDATE id=id
                    """);
                database.update("""
                    INSERT INTO course_member (course_id,user_id)
                    SELECT 1001,id FROM app_user WHERE username IN ('demo_student','demo_teacher','demo_reviewer')
                    ON DUPLICATE KEY UPDATE active=active
                    """);
            });
        };
    }

}
