package edu.learnapex;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
class RegistrationController {
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final ObjectProvider<JavaMailSender> mail;
    private final String from;
    private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder();
    private final SecureRandom random=new SecureRandom();

    RegistrationController(JdbcTemplate db,StringRedisTemplate redis,ObjectProvider<JavaMailSender> mail,
        @Value("${ACCOUNT_MAIL_FROM:}") String from) {
        this.db=db; this.redis=redis; this.mail=mail; this.from=from;
    }

    record Registration(String username,String email,String password) {}
    record Address(String email) {}
    record Verification(String code) {}
    record Reset(String code,String password) {}

    @PostMapping(value="/register",consumes="application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    void register(@RequestBody Registration request) {
        String email=email(request.email());
        if(request.username()==null || !request.username().matches("[A-Za-z0-9_-]{3,64}")) throw fail(422);
        password(request.password());
        throttle("register",email);
        if(!db.queryForList("SELECT id FROM app_user WHERE username=? OR email=?",request.username(),email).isEmpty()) return;
        String code=token();
        db.update("""
            INSERT INTO email_challenge(digest,purpose,email,username,password_hash,expires_at)
            VALUES (?,'VERIFY',?,?,?,TIMESTAMPADD(MINUTE,30,UTC_TIMESTAMP(3)))
            """,digest(code),email,request.username(),encoder.encode(request.password()));
        send(email,"LearnApex 邮箱验证","请在注册页面粘贴以下验证代码（30 分钟有效）：\n"+code);
    }

    @PostMapping(value="/email/verify",consumes="application/json")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void verify(@RequestBody Verification request) {
        var challenge=challenge(request.code(),"VERIFY");
        db.update("""
            INSERT INTO app_user(username,password_hash,nickname,role,email) VALUES (?,?,?,'STUDENT',?)
            """,challenge.get("username"),challenge.get("password_hash"),challenge.get("username"),challenge.get("email"));
        db.update("DELETE FROM email_challenge WHERE digest=?",digest(request.code()));
    }

    @PostMapping(value="/password/forgot",consumes="application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    void forgot(@RequestBody Address request) {
        String email=email(request.email());
        throttle("reset",email);
        var users=db.queryForList("SELECT id,session_epoch FROM app_user WHERE email=? AND status='ACTIVE'",email);
        if(users.isEmpty()) return;
        var user=users.get(0);
        String code=token();
        db.update("""
            INSERT INTO email_challenge(digest,purpose,email,user_id,session_epoch,expires_at)
            VALUES (?,'RESET',?,?,?,TIMESTAMPADD(MINUTE,20,UTC_TIMESTAMP(3)))
            """,digest(code),email,user.get("id"),user.get("session_epoch"));
        send(email,"LearnApex 重置密码","请在找回密码页面粘贴以下代码（20 分钟有效）：\n"+code);
    }

    @PostMapping(value="/password/reset",consumes="application/json")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    void reset(@RequestBody Reset request) {
        password(request.password());
        var challenge=challenge(request.code(),"RESET");
        if(db.update("""
            UPDATE app_user SET password_hash=?,session_epoch=session_epoch+1
            WHERE id=? AND status='ACTIVE' AND session_epoch=?
            """,encoder.encode(request.password()),challenge.get("user_id"),challenge.get("session_epoch"))!=1) throw fail(422);
        db.update("DELETE FROM email_challenge WHERE digest=?",digest(request.code()));
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void conflict() {}

    private Map<String,Object> challenge(String code,String purpose) {
        if(code==null || !code.matches("[A-Za-z0-9_-]{43}")) throw fail(422);
        var list=db.queryForList("""
            SELECT * FROM email_challenge WHERE digest=? AND purpose=? AND expires_at>UTC_TIMESTAMP(3) FOR UPDATE
            """,digest(code),purpose);
        if(list.isEmpty()) throw fail(422);
        return list.get(0);
    }

    private void throttle(String purpose,String email) {
        if(!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(
            "learnapex:account-mail:"+purpose+":"+digest(email),"1",Duration.ofSeconds(60)))) throw fail(429);
    }

    private void send(String email,String subject,String body) {
        var sender=mail.getIfAvailable();
        if(sender==null || from.isBlank()) throw fail(503);
        var message=new SimpleMailMessage();
        message.setFrom(from); message.setTo(email); message.setSubject(subject); message.setText(body);
        try { sender.send(message); }
        catch(org.springframework.mail.MailException ex) { throw fail(503); }
    }

    @org.springframework.scheduling.annotation.Scheduled(cron="0 15 * * * *")
    void expire() { db.update("DELETE FROM email_challenge WHERE expires_at<=UTC_TIMESTAMP(3)"); }

    private static String email(String raw) {
        if(raw==null) throw fail(422);
        String email=raw.strip().toLowerCase(Locale.ROOT);
        if(email.length()>254 || !email.matches("[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9.-]+\\.[a-z]{2,63}")) throw fail(422);
        return email;
    }

    private static void password(String value) {
        if(value==null || value.codePointCount(0,value.length())<12 || value.getBytes(StandardCharsets.UTF_8).length>72)
            throw fail(422);
    }

    private String token() {
        byte[] bytes=new byte[32]; random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static ResponseStatusException fail(int status) { return new ResponseStatusException(HttpStatus.valueOf(status)); }
}
