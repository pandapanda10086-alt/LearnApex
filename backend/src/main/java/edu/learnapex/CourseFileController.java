package edu.learnapex;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class CourseFileController {
    private static final int MAX = 5*1024*1024;
    private final JdbcTemplate db;
    private final IdentityController auth;

    CourseFileController(JdbcTemplate db,IdentityController auth) { this.db=db; this.auth=auth; }

    @PostMapping(value="/courses/{course}/lessons/{lesson}/files",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Map<String,String> upload(@PathVariable long course,@PathVariable long lesson,@RequestParam String title,
        @RequestPart MultipartFile file,@CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) throws IOException {
        var actor=auth.requireWrite(token,csrf).account();
        if(!actor.role().equals("TEACHER")) throw fail(403);
        if(db.queryForList("""
            SELECT l.id FROM lesson l JOIN course c ON c.id=l.course_id
            JOIN course_member m ON m.course_id=c.id AND m.user_id=? AND m.active
            WHERE c.id=? AND l.id=? AND c.state<>'ARCHIVED' AND l.state<>'ARCHIVED' FOR UPDATE
            """,actor.id(),course,lesson).isEmpty()) throw fail(404);
        if(title.isBlank() || title.length()>120 || file.isEmpty()) throw fail(422);
        if(file.getSize()>MAX) throw fail(413);
        byte[] bytes=file.getBytes();
        String type=detect(bytes);
        String suffix=switch(type) {case "application/pdf" -> ".pdf"; case "image/png" -> ".png"; default -> ".jpg";};
        String filename=title.strip().replaceAll("[\\p{Cntrl}/\\\\]","_")+suffix;
        var key=new GeneratedKeyHolder();
        db.update(connection->{
            var stmt=connection.prepareStatement("""
                INSERT INTO resource(lesson_id,title,url,file_name,file_type) VALUES (?,?,'',?,?)
                """,Statement.RETURN_GENERATED_KEYS);
            stmt.setLong(1,lesson); stmt.setString(2,title.strip()); stmt.setString(3,filename); stmt.setString(4,type);
            return stmt;
        },key);
        long id=Objects.requireNonNull(key.getKey()).longValue();
        db.update("INSERT INTO resource_upload(resource_id,bytes) VALUES (?,?)",id,bytes);
        db.update("UPDATE resource SET url=? WHERE id=?","/api/v1/resources/"+id+"/file",id);
        return Map.of("id",Long.toString(id));
    }

    @GetMapping("/resources/{id}/file")
    ResponseEntity<byte[]> download(@PathVariable long id,@CookieValue(name="learnapex_session",required=false) String token) {
        var actor=auth.requireSession(token).account();
        var rows=db.query("""
            SELECT r.file_name,r.file_type,f.bytes FROM resource r JOIN resource_upload f ON f.resource_id=r.id
            JOIN lesson l ON l.id=r.lesson_id JOIN course c ON c.id=l.course_id
            WHERE r.id=? AND (?='ADMIN' OR
                (?='STUDENT' AND c.state='PUBLISHED' AND l.state='PUBLISHED' AND r.state='PUBLISHED') OR
                (?='TEACHER' AND EXISTS(SELECT 1 FROM course_member m
                    WHERE m.course_id=c.id AND m.user_id=? AND m.active)))
            """,(row,index)->new File(row.getString(1),row.getString(2),row.getBytes(3)),
            id,actor.role(),actor.role(),actor.role(),actor.id());
        if(rows.isEmpty()) throw fail(404);
        var file=rows.get(0);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.type()))
            .header("Content-Disposition",ContentDisposition.attachment().filename(file.name(),StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(file.bytes());
    }

    private record File(String name,String type,byte[] bytes) {}

    private static String detect(byte[] data) {
        if(prefix(data,0x25,0x50,0x44,0x46,0x2D)) return "application/pdf";
        if(prefix(data,0x89,0x50,0x4E,0x47,0x0D,0x0A,0x1A,0x0A)) return "image/png";
        if(prefix(data,0xFF,0xD8,0xFF)) return "image/jpeg";
        throw fail(422);
    }

    private static boolean prefix(byte[] data,int... signature) {
        if(data.length<signature.length) return false;
        for(int i=0;i<signature.length;i++) if(Byte.toUnsignedInt(data[i])!=signature[i]) return false;
        return true;
    }

    private static ResponseStatusException fail(int status) {
        return new ResponseStatusException(HttpStatus.valueOf(status));
    }
}
