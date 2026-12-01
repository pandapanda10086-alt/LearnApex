package edu.learnapex;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/imports")
class ImportController {
    private final JdbcTemplate db;
    private final IdentityController identity;
    private final ObjectMapper json;
    private final Set<String> hosts;
    private static final List<String> HEADER=List.of("courseId","lessonId","title","url","source","license");

    ImportController(JdbcTemplate db,IdentityController identity,ObjectMapper json,
        @Value("${IMPORT_ALLOWED_HOSTS:}") String hosts) {
        this.db=db; this.identity=identity; this.json=json;
        this.hosts=new HashSet<>(Arrays.asList(hosts.toLowerCase(Locale.ROOT).split("\\s*,\\s*")));
    }

    @GetMapping
    List<Map<String,Object>> audit(@CookieValue(name="learnapex_session",required=false) String token) {
        long user=admin(identity.requireSession(token).account());
        return db.queryForList("""
            SELECT CAST(id AS CHAR) id,digest,state,imported_count,created_at,committed_at
            FROM resource_import WHERE operator_id=? ORDER BY id DESC LIMIT 100
            """,user);
    }

    @PostMapping(value="/preview",consumes="text/csv")
    @Transactional
    Map<String,Object> preview(@CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf,@RequestBody byte[] body) {
        long user=admin(identity.requireWrite(token,csrf).account());
        if(body.length>5*1024*1024 || body.length==0) throw fail(422);
        String digest=hash(body);
        var existing=db.queryForList("SELECT * FROM resource_import WHERE operator_id=? AND digest=?",user,digest);
        if(!existing.isEmpty()) return view(existing.get(0));
        String input;
        try { input=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body)).toString(); }
        catch(java.nio.charset.CharacterCodingException ex) { throw fail(422); }
        if(input.startsWith("\uFEFF")) input=input.substring(1);
        var records=new ArrayList<List<String>>();
        var errors=new ArrayList<Map<String,Object>>();
        String[] lines=input.split("\\R",-1);
        if(lines.length==0) throw fail(422);
        if(!HEADER.equals(parse(lines[0]))) errors.add(Map.of("line",1,"message","表头必须为 "+String.join(",",HEADER)));
        if(lines.length>1002 || (lines.length==1002 && !lines[1001].isEmpty()))
            errors.add(Map.of("line",1002,"message","最多 1000 条数据"));
        for(int index=1;index<Math.min(lines.length,1001);index++) {
            if(index==lines.length-1 && lines[index].isEmpty()) continue;
            var row=parse(lines[index]);
            String problem=problem(row,false);
            if(problem==null) records.add(row);
            else errors.add(Map.of("line",index+1,"message",problem));
        }
        if(records.isEmpty() && errors.isEmpty()) errors.add(Map.of("line",2,"message","请提供资源记录"));
        db.update("""
            INSERT INTO resource_import(operator_id,digest,records,errors,state) VALUES (?,?,?,?,?)
            ON DUPLICATE KEY UPDATE id=id
            """,user,digest,write(records),write(errors),errors.isEmpty()?"PREVIEW":"INVALID");
        return view(db.queryForMap("SELECT * FROM resource_import WHERE operator_id=? AND digest=?",user,digest));
    }

    @PostMapping("/{id}/commit")
    @Transactional
    Map<String,Object> commit(@PathVariable long id,@CookieValue(name="learnapex_session",required=false) String token,
        @RequestHeader(name="X-CSRF-Token",required=false) String csrf) {
        long user=admin(identity.requireWrite(token,csrf).account());
        var rows=db.queryForList("SELECT * FROM resource_import WHERE id=? AND operator_id=? FOR UPDATE",id,user);
        if(rows.isEmpty()) throw fail(404);
        var batch=rows.get(0);
        if("COMMITTED".equals(batch.get("state"))) return view(batch);
        if(!"PREVIEW".equals(batch.get("state"))) throw fail(409);
        int count=0;
        for(var input:read(batch.get("records").toString())) {
            var record=new ArrayList<String>();
            input.forEach(field->record.add(field.asText()));
            if(problem(record,true)!=null) throw fail(409);
            long lesson=Long.parseLong(record.get(1));
            String key=hash(URI.create(record.get(3)).normalize().toASCIIString().getBytes(StandardCharsets.UTF_8));
            int exists=db.queryForObject("SELECT COUNT(*) FROM resource WHERE lesson_id=? AND (import_key=? OR url=?)",
                Integer.class,lesson,key,record.get(3));
            if(exists==0) count+=db.update("""
                INSERT INTO resource(lesson_id,title,url,source,license,import_key) VALUES (?,?,?,?,?,?)
                """,lesson,record.get(2),record.get(3),record.get(4),record.get(5),key);
        }
        db.update("UPDATE resource_import SET state='COMMITTED',imported_count=?,committed_at=UTC_TIMESTAMP(3) WHERE id=?",count,id);
        return view(db.queryForMap("SELECT * FROM resource_import WHERE id=?",id));
    }

    private String problem(List<String> row,boolean lock) {
        if(row.size()!=6 || row.stream().anyMatch(String::isBlank)) return "需要六个非空字段";
        if(row.get(2).length()>120 || row.get(3).length()>2048 ||
           row.get(4).length()>120 || row.get(5).length()>128) return "字段超长";
        try {
            URI uri=URI.create(row.get(3));
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null ||
                !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) return "链接不属于允许的 HTTPS 来源";
            long course=Long.parseLong(row.get(0)),lesson=Long.parseLong(row.get(1));
            if(db.queryForList("""
                SELECT l.id FROM lesson l JOIN course c ON c.id=l.course_id
                WHERE c.id=? AND l.id=? AND c.state<>'ARCHIVED' AND l.state<>'ARCHIVED'
                """+(lock?" FOR UPDATE":""),course,lesson).isEmpty()) return "课程与章节不匹配或已归档";
        } catch(IllegalArgumentException ex) { return "课程编号、章节编号或链接格式无效"; }
        return null;
    }

    private List<String> parse(String line) {
        var result=new ArrayList<String>();
        StringBuilder value=new StringBuilder();
        boolean quote=false,closed=false;
        for(int i=0;i<line.length();i++) {
            char ch=line.charAt(i);
            if(quote) {
                if(ch!='"') value.append(ch);
                else if(i+1<line.length() && line.charAt(i+1)=='"') { value.append('"'); i++; }
                else { quote=false; closed=true; }
            } else if(ch==',') {
                result.add(value.toString().strip()); value.setLength(0); closed=false;
            } else if(closed) return List.of();
            else if(ch=='"') {
                if(value.length()!=0) return List.of();
                quote=true;
            } else value.append(ch);
        }
        if(quote) return List.of();
        result.add(value.toString().strip());
        return result;
    }

    private Map<String,Object> view(Map<String,Object> row) {
        return Map.of("id",row.get("id").toString(),"digest",row.get("digest"),"state",row.get("state"),
            "errors",read(row.get("errors").toString()),"validRows",read(row.get("records").toString()).size(),
            "imported",row.get("imported_count")==null?0:row.get("imported_count"));
    }
    private JsonNode read(String text) {
        try { return json.readTree(text); } catch(Exception ex) { throw new IllegalStateException(ex); }
    }
    private String write(Object value) {
        try { return json.writeValueAsString(value); } catch(Exception ex) { throw new IllegalStateException(ex); }
    }
    private String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(Exception ex) { throw new IllegalStateException(ex); }
    }
    private long admin(IdentityController.Account account) {
        if(!account.role().equals("ADMIN")) throw fail(403);
        return account.id();
    }
    private static ResponseStatusException fail(int code) { return new ResponseStatusException(HttpStatus.valueOf(code)); }
}
