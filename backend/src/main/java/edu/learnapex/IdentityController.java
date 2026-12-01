package edu.learnapex;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class IdentityController {
    private static final String COOKIE = "learnapex_session";
    private static final Duration TTL = Duration.ofHours(8);
    private final JdbcTemplate database;
    private final StringRedisTemplate redis;
    private final boolean secureCookie;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String missingAccountHash = passwords.encode("unused-password-for-timing");
    private final SecureRandom random = new SecureRandom();

    IdentityController(JdbcTemplate database, StringRedisTemplate redis,
                       @Value("${learnapex.secure-cookie:true}") boolean secureCookie) {
        this.database = database;
        this.redis = redis;
        this.secureCookie = secureCookie;
    }

    record Credentials(String username, String password) {}
    record PasswordChange(String currentPassword, String newPassword) {}
    record Account(long id, String name, String hash, String role, int epoch) {}
    record Session(Account account, String csrf) {}

    @PostMapping(value = "/auth/login", consumes = "application/json")
    ResponseEntity<Map<String, String>> login(@RequestBody Credentials input,
            @CookieValue(name = COOKIE, required = false) String previous) {
        if (input.username() == null || input.username().isBlank() || input.username().length() > 64
                || !validPassword(input.password())) {
            throw error(HttpStatus.UNAUTHORIZED);
        }
        String rateKey = "learnapex:login:" + input.username().toLowerCase(Locale.ROOT);
        redis.opsForValue().setIfAbsent(rateKey, "0", Duration.ofMinutes(1));
        Long count = redis.opsForValue().increment(rateKey);
        if (count != null && count == 1) redis.expire(rateKey, Duration.ofMinutes(1));
        if (count != null && count > 10) throw error(HttpStatus.TOO_MANY_REQUESTS);
        Account account = lookup("username", input.username());
        if (!passwords.matches(input.password(), account == null ? missingAccountHash : account.hash())
                || account == null) throw error(HttpStatus.UNAUTHORIZED);
        redis.delete(rateKey);

        String token = randomToken();
        String csrf = randomToken();
        if (validToken(previous)) redis.delete(key(previous));
        redis.opsForValue().set(key(token), account.id() + ":" + account.epoch() + ":" + csrf, TTL);
        return ResponseEntity.ok().header("Set-Cookie", cookie(token, TTL).toString())
            .header("Cache-Control", "no-store").body(view(new Session(account, csrf)));
    }

    @GetMapping("/auth/me")
    ResponseEntity<Map<String, String>> me(@CookieValue(name = COOKIE, required = false) String token) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(view(requireSession(token)));
    }

    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf) {
        requireWrite(token, csrf);
        redis.delete(key(token));
        return clearedCookie();
    }

    @PutMapping("/auth/password")
    ResponseEntity<Void> changePassword(@CookieValue(name = COOKIE, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf,
            @RequestBody PasswordChange input) {
        Account actor = requireWrite(token, csrf).account();
        if (!validPassword(input.currentPassword()) || !passwords.matches(input.currentPassword(), actor.hash())) {
            throw error(HttpStatus.FORBIDDEN);
        }
        if (!validPassword(input.newPassword()) || input.newPassword().codePointCount(0, input.newPassword().length()) < 12
                || input.currentPassword().equals(input.newPassword())) throw error(HttpStatus.UNPROCESSABLE_ENTITY);
        int updated = database.update("""
            UPDATE app_user SET password_hash=?,session_epoch=session_epoch+1
            WHERE id=? AND status='ACTIVE' AND session_epoch=?
            """, passwords.encode(input.newPassword()), actor.id(), actor.epoch());
        if (updated == 0) throw error(HttpStatus.UNAUTHORIZED);
        return clearedCookie();
    }

    @PutMapping("/admin/users/{id}/disable")
    ResponseEntity<Void> disable(@PathVariable long id,
            @CookieValue(name = COOKIE, required = false) String token,
            @RequestHeader(name = "X-CSRF-Token", required = false) String csrf) {
        Account actor = requireWrite(token, csrf).account();
        if (!actor.role().equals("ADMIN") || actor.id() == id) throw error(HttpStatus.FORBIDDEN);
        int updated = database.update("""
            UPDATE app_user SET status='DISABLED',session_epoch=session_epoch+1
            WHERE id=? AND status='ACTIVE'
            """, id);
        if (updated == 0 && !Boolean.TRUE.equals(database.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM app_user WHERE id=?)", Boolean.class, id))) {
            throw error(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/courses/{id}")
    ResponseEntity<Map<String, Object>> course(@PathVariable long id,
            @CookieValue(name = COOKIE, required = false) String token) {
        Account actor = requireSession(token).account();
        var courses = database.queryForList("""
            SELECT c.id,c.title,c.description,c.state FROM course c WHERE c.id=? AND (
                ?='ADMIN' OR (?='STUDENT' AND c.state='PUBLISHED')
                OR (?='TEACHER' AND EXISTS(SELECT 1 FROM course_member m
                     WHERE m.course_id=c.id AND m.user_id=? AND m.active)))
            """, id, actor.role(), actor.role(), actor.role(), actor.id());
        if (courses.isEmpty()) throw error(HttpStatus.NOT_FOUND);
        var course = courses.get(0);
        course.put("id", Long.toString(id));
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(course);
    }

    @ExceptionHandler(RedisConnectionFailureException.class)
    ResponseEntity<Map<String, String>> redisUnavailable() {
        return ResponseEntity.status(503).body(Map.of("code", "SESSION_STORE_UNAVAILABLE"));
    }

    private Account lookup(String column, Object value) {
        var rows = database.query("""
            SELECT id,username,password_hash,role,session_epoch FROM app_user
            WHERE status='ACTIVE' AND
            """ + (column.equals("id") ? " id=?" : " username=?"),
            (row, index) -> new Account(row.getLong(1), row.getString(2),
                row.getString(3), row.getString(4), row.getInt(5)), value);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Session requireSession(String token) {
        if (!validToken(token)) throw error(HttpStatus.UNAUTHORIZED);
        String value = redis.opsForValue().get(key(token));
        if (value == null) throw error(HttpStatus.UNAUTHORIZED);
        String[] fields = value.split(":", 3);
        Account account = lookup("id", Long.parseLong(fields[0]));
        if (account == null || account.epoch() != Integer.parseInt(fields[1])) {
            throw error(HttpStatus.UNAUTHORIZED);
        }
        return new Session(account, fields[2]);
    }

    private Session requireWrite(String token, String csrf) {
        Session session = requireSession(token);
        if (!validToken(csrf) || !MessageDigest.isEqual(session.csrf().getBytes(StandardCharsets.US_ASCII),
                csrf.getBytes(StandardCharsets.US_ASCII))) throw error(HttpStatus.FORBIDDEN);
        return session;
    }

    private Map<String, String> view(Session session) {
        Account account = session.account();
        return Map.of("id", Long.toString(account.id()), "username", account.name(),
            "role", account.role(), "csrfToken", session.csrf());
    }

    private ResponseEntity<Void> clearedCookie() {
        return ResponseEntity.noContent().header("Set-Cookie", cookie("", Duration.ZERO).toString()).build();
    }

    private ResponseCookie cookie(String value, Duration age) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(secureCookie)
            .sameSite("Lax").path("/").maxAge(age).build();
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean validToken(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{43}");
    }

    private static boolean validPassword(String password) {
        return password != null && !password.isEmpty() && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private static String key(String token) {
        return "learnapex:session:" + token;
    }

    private static ResponseStatusException error(HttpStatus status) {
        return new ResponseStatusException(status);
    }
}
