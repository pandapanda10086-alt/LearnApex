package edu.learnapex;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/chat/sessions")
class ChatController {
    private final IdentityController identity;
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String modelUrl,modelKey,modelName;
    private final int timeout;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final DefaultRedisScript<Long> RATE=new DefaultRedisScript<>(
        "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],60) end; return n",Long.class);

    ChatController(IdentityController identity,JdbcTemplate db,StringRedisTemplate redis,ObjectMapper json,
        @Value("${MODEL_CHAT_URL:}") String modelUrl,@Value("${MODEL_API_KEY:}") String modelKey,
        @Value("${MODEL_NAME:}") String modelName,@Value("${MODEL_TIMEOUT_SECONDS:55}") int timeout) {
        this.identity=identity; this.db=db; this.redis=redis; this.json=json;
        this.modelUrl=modelUrl; this.modelKey=modelKey; this.modelName=modelName; this.timeout=Math.max(1,Math.min(55,timeout));
    }

    record Start(Long courseId,Long lessonId,String title) {}
    record Ask(String text) {}

    @GetMapping
    List<Map<String,Object>> history(@CookieValue(name="learnapex_session",required=false) String token) {
        return db.queryForList("SELECT CAST(id AS CHAR) id,title FROM chat_session WHERE user_id=? ORDER BY id DESC LIMIT 100",
            student(identity.requireSession(token).account()).id());
    }

    @PostMapping
    Map<String,String> create(@RequestBody Start input,@CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        var actor=student(identity.requireWrite(token,csrf).account());
        if(input.title()==null || input.title().isBlank() || input.title().length()>120) throw fail(422);
        if(input.courseId()!=null && db.queryForList("SELECT id FROM course WHERE id=? AND state='PUBLISHED'",input.courseId()).isEmpty())
            throw fail(404);
        if(input.lessonId()!=null) chapter(input.courseId(),input.lessonId());
        return Map.of("id",Long.toString(insert("INSERT INTO chat_session(user_id,course_id,lesson_id,title) VALUES (?,?,?,?)",
            actor.id(),input.courseId(),input.lessonId(),input.title().strip())));
    }

    @GetMapping("/{id}")
    List<Map<String,Object>> detail(@PathVariable long id,@CookieValue(name="learnapex_session",required=false) String token) {
        own(id,student(identity.requireSession(token).account()).id());
        var turns=db.queryForList("SELECT question,answer,status FROM chat_turn WHERE session_id=? ORDER BY id DESC LIMIT 200",id);
        Collections.reverse(turns);
        return turns;
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id,@CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        long user=student(identity.requireWrite(token,csrf).account()).id();
        if(db.update("DELETE FROM chat_session WHERE id=? AND user_id=?",id,user)==0) throw fail(404);
    }

    @PostMapping("/{id}/messages")
    ResponseEntity<StreamingResponseBody> ask(@PathVariable long id,@RequestBody Ask input,
        @CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        long user=student(identity.requireWrite(token,csrf).account()).id();
        var session=own(id,user);
        var lesson=session.get("lesson_id")==null?Map.<String,Object>of():chapter(session.get("course_id"),session.get("lesson_id"));
        if(input.text()==null || input.text().isBlank() || input.text().length()>2000) throw fail(422);
        if(modelUrl.isBlank() || modelKey.isBlank() || modelName.isBlank()) throw fail(503);
        if(redis.execute(RATE,List.of("learnapex:chat-rate:"+user))>10) throw fail(429);
        String guard="learnapex:chat-active:"+id;
        String owner=UUID.randomUUID().toString();
        if(!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(guard,owner,Duration.ofSeconds(75)))) throw fail(409);
        try {
            var context=db.queryForList("""
                SELECT title,description FROM course WHERE id=? AND state='PUBLISHED'
                """,session.get("course_id"));
            List<Map<String,String>> messages=new ArrayList<>();
            String title=context.isEmpty()?"":context.get(0).get("title").toString();
            messages.add(Map.of("role","system","content","你是 LearnApex 学习助教。给出清晰的学习解释。当前课程："+title));
            var turns=db.queryForList("""
                SELECT question,answer FROM chat_turn WHERE session_id=? AND status='COMPLETE' ORDER BY id DESC LIMIT 10
                """,id);
            Collections.reverse(turns);
            for(var turn:turns) {
                messages.add(Map.of("role","user","content",turn.get("question").toString()));
                messages.add(Map.of("role","assistant","content",turn.get("answer").toString()));
            }
            String question=input.text();
            if(!lesson.isEmpty()) {
                String body=lesson.get("body").toString();
                question="【章节参考资料】\n"+lesson.get("title")+"\n"+body.substring(0,Math.min(body.length(),6000))
                    +"\n【学生问题】\n"+question;
            }
            messages.add(Map.of("role","user","content",question));
            URI endpoint=URI.create(modelUrl);
            Map<String,Object> payload=new LinkedHashMap<>(Map.of(
                "model",modelName,"stream",true,"messages",messages));
            if("api.deepseek.com".equalsIgnoreCase(endpoint.getHost())) {
                payload.put("thinking",Map.of("type","disabled"));
                payload.put("max_tokens",2048);
            }
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(timeout))
                .header("Authorization","Bearer "+modelKey).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
            long turn=insert("INSERT INTO chat_turn(session_id,question,answer,status) VALUES (?,?,'','PENDING')",id,input.text());
            return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering","no").body(out->stream(request,turn,guard,owner,out));
        } catch(Exception error) {
            release(guard,owner);
            throw fail(503);
        }
    }

    private void stream(HttpRequest request,long turn,String guard,String owner,OutputStream out) throws IOException {
        StringBuilder answer=new StringBuilder();
        boolean completed=false;
        CompletableFuture<HttpResponse<InputStream>> pending=client.sendAsync(request,HttpResponse.BodyHandlers.ofInputStream());
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(timeout);
        try {
            var response=pending.get(timeout,TimeUnit.SECONDS);
            try(var input=response.body()) {
                if(response.statusCode()!=200) throw new IOException("Provider rejected the request");
                var close=CompletableFuture.runAsync(()->{try { input.close(); } catch(IOException ignored) {}},
                    CompletableFuture.delayedExecutor(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS));
                try(var reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8))) {
                    String line;
                    while((line=reader.readLine())!=null) {
                        if(!line.startsWith("data:")) continue;
                        String data=line.substring(5).strip();
                        if(data.equals("[DONE]")) { completed=true; break; }
                        String delta=json.readTree(data).path("choices").path(0).path("delta").path("content").asText("");
                        if(answer.length()+delta.length()>30000) throw new IOException("Response too large");
                        if(!delta.isEmpty()) { answer.append(delta); emit(out,"delta",delta); }
                    }
                } finally { close.cancel(false); }
            }
            if(!completed) throw new IOException("Stream ended before completion");
        } catch(Exception error) {
            emit(out,"error",System.nanoTime()>=deadline || error instanceof TimeoutException || error.getCause() instanceof HttpTimeoutException
                ? "回答超时，请重试。" : "回答中断，请重试。");
        } finally {
            pending.cancel(true);
            try { db.update("UPDATE chat_turn SET answer=?,status=? WHERE id=?",answer.toString(),completed?"COMPLETE":"FAILED",turn); }
            finally { release(guard,owner); }
        }
        if(completed) emit(out,"done","");
    }

    private void release(String key,String owner) {
        redis.execute(new DefaultRedisScript<>(
            "if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1]) end return 0",Long.class),
            List.of(key),owner);
    }
    private void emit(OutputStream out,String event,String data) throws IOException {
        out.write(("event: "+event+"\ndata: "+json.writeValueAsString(data)+"\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private Map<String,Object> chapter(Object course,Object lesson) {
        var rows=db.queryForList("""
            SELECT l.title,l.body FROM lesson l JOIN course c ON c.id=l.course_id
            WHERE c.id=? AND l.id=? AND c.state='PUBLISHED' AND l.state='PUBLISHED'
            """,course,lesson);
        if(rows.isEmpty()) throw fail(404);
        return rows.get(0);
    }

    private Map<String,Object> own(long id,long user) {
        var rows=db.queryForList("SELECT course_id,lesson_id FROM chat_session WHERE id=? AND user_id=?",id,user);
        if(rows.isEmpty()) throw fail(404);
        return rows.get(0);
    }

    private long insert(String sql,Object... values) {
        var key=new GeneratedKeyHolder();
        db.update(connection->{
            var statement=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            for(int i=0;i<values.length;i++) statement.setObject(i+1,values[i]);
            return statement;
        },key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }
    private IdentityController.Account student(IdentityController.Account actor) {
        if(!actor.role().equals("STUDENT")) throw fail(403);
        return actor;
    }
    private static ResponseStatusException fail(int code) { return new ResponseStatusException(HttpStatus.valueOf(code)); }
}
