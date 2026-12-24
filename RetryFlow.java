import com.sun.net.httpserver.*;
import com.google.gson.Gson;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import static java.nio.charset.StandardCharsets.UTF_8;

import jakarta.mail.*;
import jakarta.mail.internet.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
public class RetryFlow {
    static final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    static final java.security.SecureRandom random = new java.security.SecureRandom();
    static String token(){
        byte[] bytes=new byte[24];random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
    static String digest(String value)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
    }
    static final Set<Integer> busy=ConcurrentHashMap.newKeySet();
    static volatile int capacity=2;
    static volatile String admin;
    static final ExecutorService pool=Executors.newFixedThreadPool(6);
    static final ExecutorService mail=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(100),new ThreadPoolExecutor.DiscardPolicy());

    static final Gson json = new Gson();
    static final String worker = UUID.randomUUID().toString().substring(0,8);
    static long now(){ return System.currentTimeMillis(); }
    static Connection db() throws SQLException {
        var env = System.getenv();
        return DriverManager.getConnection(env.getOrDefault("DB_URL","jdbc:h2:./studio;DB_CLOSE_DELAY=-1"),
                env.getOrDefault("DB_USER","sa"),env.getOrDefault("DB_PASSWORD",""));
    }
    static PreparedStatement sql(Connection c,String query,Object... args) throws SQLException {
        var p=c.prepareStatement(query);
        for(int i=0;i<args.length;i++) p.setObject(i+1,args[i]);
        return p;
    }
    static void init() throws Exception {
        try(var c=db()){
            c.createStatement().execute("""
                CREATE TABLE IF NOT EXISTS rf_jobs(
                    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    account VARCHAR(40), created BIGINT, notify_mail INT DEFAULT 0, title VARCHAR(100), kind VARCHAR(20), payload VARCHAR(4000),
                    priority INT, retries INT, attempts INT DEFAULT 0,
                    state VARCHAR(16) DEFAULT 'Queued', due BIGINT,
                    owner VARCHAR(16), result VARCHAR(500), history TEXT DEFAULT '')
                """);
            c.createStatement().execute("CREATE INDEX IF NOT EXISTS rf_ready ON rf_jobs(state,due)");
        }
    }
    static final boolean demo="true".equals(System.getenv("MAIL_TEST"));
    static final String inbox=demo?"demo_inbox":"verified_inbox";
    static final ExecutorService codes=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(30),new ThreadPoolExecutor.AbortPolicy());
    record MailRequest(String name,String email,String password,String code){}
    static boolean enabled(){
        return System.getenv("SMTP_HOST")!=null && (!demo || "true".equals(System.getenv("DEMO_OTP")));
    }
    static void issue(Connection c,String name,String purpose,String address)throws Exception{
        var old=sql(c,"SELECT sent FROM rf_codes WHERE account=? AND purpose=?",name,purpose).executeQuery();
        if(old.next() && old.getLong(1)>now()-60000)return;
        String code=String.format(Locale.ROOT,"%06d",random.nextInt(1000000));
        sql(c,"DELETE FROM rf_codes WHERE account=? AND purpose=?",name,purpose).executeUpdate();
        sql(c,"INSERT INTO rf_codes VALUES(?,?,?,?,?,?)",name,purpose,address,encoder.encode(code),now(),5).executeUpdate();
        codes.execute(()->{
            try{
                boolean reset=purpose.endsWith(" reset");
                String title=reset?"Reset your password":"Verify your email";
                String subject=reset?"Your RetryFlow password reset code":"Your RetryFlow email verification code";
                String intro="Hi "+name+", use this code to "+(reset?"reset your password.":"verify your email address.");
                String note="This code expires in 10 minutes. Do not share it with anyone.";
                String label=demo?"RetryFlow · Mailpit test":"RetryFlow";
                String html="""
                    <html><body style="margin:0;background:#f1f5f9;padding:24px 12px">
                    <div style="max-width:460px;margin:auto;padding:28px;background:#fff;border:1px solid #dae5ea;border-radius:16px;color:#172e42;font:16px/1.55 'Segoe UI',Arial,sans-serif">
                    <strong style="color:#08766a;font-size:16px">%s</strong>
                    <h1 style="margin:20px 0 8px;font-size:25px;line-height:1.25;font-weight:600">%s</h1>
                    <p>%s</p>
                    <div style="background:#e6f7f3;color:#075f56;border-radius:10px;text-align:center;padding:14px;font-size:32px;letter-spacing:5px;font-weight:700">%s</div>
                    <p style="font-size:15px;color:#43586b">%s</p>
                    <div style="border-top:1px solid #dde6ec;padding-top:16px;color:#536578;font-size:14px">If you didn't request this code, you can ignore this email.</div>
                    </div></body></html>
                    """.formatted(label,title,intro,code,note);
                Reports.deliver(address,subject,label+"\n"+intro+"\n"+code+"\n"+note,html);
            }
            catch(Exception e){System.err.println("Recovery email delivery failed. Check SMTP settings.");}
        });
    }
    static String consume(Connection c,String name,String purpose,String code)throws Exception{
        var r=sql(c,"SELECT address,secret FROM rf_codes WHERE account=? AND purpose=? AND remaining>0 AND sent>? FOR UPDATE",
            name,purpose,now()-600000).executeQuery();
        check(r.next());
        if(code==null || !code.matches("[0-9]{6}") || !encoder.matches(code,r.getString(2))){
            sql(c,"UPDATE rf_codes SET remaining=remaining-1 WHERE account=? AND purpose=?",name,purpose).executeUpdate();
            c.commit();throw new IllegalArgumentException();
        }
        String address=r.getString(1);
        sql(c,"DELETE FROM rf_codes WHERE account=?",name).executeUpdate();
        return address;
    }
    static void setup() throws Exception {
        init();
        try(var c=db();var st=c.createStatement()){
            st.execute("CREATE TABLE IF NOT EXISTS rf_accounts(name VARCHAR(40) PRIMARY KEY, pass VARCHAR(100), recovery VARCHAR(64), seq BIGINT GENERATED ALWAYS AS IDENTITY)");
            st.execute("ALTER TABLE rf_accounts ADD COLUMN IF NOT EXISTS verified_inbox VARCHAR(254)");
            st.execute("ALTER TABLE rf_accounts ADD COLUMN IF NOT EXISTS demo_inbox VARCHAR(254)");
            st.execute("CREATE TABLE IF NOT EXISTS rf_codes(account VARCHAR(40),purpose VARCHAR(32),address VARCHAR(254),secret VARCHAR(100),sent BIGINT,remaining INT,PRIMARY KEY(account,purpose))");
            st.execute("CREATE TABLE IF NOT EXISTS rf_sessions(sid VARCHAR(64) PRIMARY KEY, account VARCHAR(40), expires BIGINT)");
            st.execute("CREATE TABLE IF NOT EXISTS rf_edges(child BIGINT, parent BIGINT, PRIMARY KEY(child,parent))");
            st.execute("CREATE INDEX IF NOT EXISTS rf_recent ON rf_jobs(account,id)");
            st.execute("CREATE INDEX IF NOT EXISTS rf_sessions_exp ON rf_sessions(expires)");
            var a=st.executeQuery("SELECT name FROM rf_accounts ORDER BY seq LIMIT 1");
            if(a.next())admin=a.getString(1);
        }
    }
    static final String eligible="""
       FROM rf_jobs j WHERE state IN ('Queued','Retrying','Running') AND due<=?
       AND NOT EXISTS(SELECT 1 FROM rf_edges e JOIN rf_jobs p ON p.id=e.parent
                      WHERE e.child=j.id AND p.state<>'Completed')
       """;
    static void dispatch(){
        try(var c=db()){
            var r=sql(c,"SELECT COUNT(*) "+eligible,now()).executeQuery();r.next();
            int slots=Math.min(capacity-busy.size(),r.getInt(1));
            for(int i=1;i<=capacity && slots>0;i++){
                final int slot=i;
                if(busy.add(slot)){
                    slots--;
                    pool.execute(()->{try{poll(worker+"-"+slot);}finally{busy.remove(slot);}});
                }
            }
        }catch(Exception e){e.printStackTrace();}
    }
    // Compare-and-set prevents two workers from winning the same attempt.
    static void poll(String worker){
        try(var c=db()){
            long time=now();
            var r=sql(c,"SELECT j.* "+eligible+" ORDER BY (priority + FLOOR((?-due)/300000.0)) DESC,due,id LIMIT 1",time,time).executeQuery();
            if(!r.next()) return;
            long id=r.getLong("id");
            int n=r.getInt("attempts")+1, limit=r.getInt("retries")+1;
            String kind=r.getString("kind"), input=r.getString("payload");
            if(n>limit){
                sql(c,"UPDATE rf_jobs SET state='Dead', result='Worker lease expired' WHERE id=? AND state='Running' AND due<=? AND attempts=?",id,time,n-1).executeUpdate();
                return;
            }
            String event=java.time.Instant.now()+"  #"+n+"  "+worker+" ";
            if(sql(c,"UPDATE rf_jobs SET state='Running',owner=?,attempts=?,due=?,history=history || ? WHERE id=? AND attempts=? AND state=? AND due<=?",
                    worker,n,time+30000,event+"started\n",id,n-1,r.getString("state"),time).executeUpdate()!=1) return;
            if(kind.equals("Recovery")||kind.equals("Failure")) Thread.sleep(500);
            String result, state="Completed";
            try {
                result=switch(kind){
                    case "SHA-256" -> HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8)));
                    case "Words" -> "Word count = "+input.strip().split("\\s+").length;
                    case "Email" -> Reports.send(input);
                    case "Recovery" -> {
                        if(n<3) throw new IllegalStateException("Simulated outage");
                        yield "Service recovered";
                    }
                    default -> throw new IllegalStateException("Simulated permanent failure");
                };
            } catch(Exception ex){
                state=n<limit?"Retrying":"Dead";
                result=ex instanceof IllegalStateException?ex.getMessage():"SMTP delivery failed";
            }
            long due=now()+(state.equals("Retrying")?(3000L<<(n-1))+ThreadLocalRandom.current().nextInt(750):0);
            // Reject a stale worker's result after lease reassignment.
            int changed=sql(c,"UPDATE rf_jobs SET state=?,result=?,due=?,history=history || ? WHERE id=? AND owner=? AND attempts=? AND state='Running'",
                state,result,due,java.time.Instant.now()+"  "+state+"  "+result+"\n",id,worker,n).executeUpdate();
            if(changed==1 && !state.equals("Retrying") && r.getInt("notify_mail")==1){
                String message="Job #"+id+" ("+kind+") finished: "+state+" after "+n+" attempt(s).";
                mail.execute(()->{try{Reports.send(message);}catch(Exception ex){System.err.println("Notification failed for "+id);}});
            }
        } catch(Exception e){e.printStackTrace();}
    }
    record Job(String title,String kind,String payload,int priority,int retries,int delay,long[] parents,int runs,int every,boolean notifyMail){}
    static void check(boolean ok){if(!ok) throw new IllegalArgumentException();}
    static void reply(HttpExchange x,int status,String type,String body) throws Exception {
        byte[] data=body.getBytes(UTF_8);
        x.getResponseHeaders().set("Content-Type",type+"; charset=utf-8");
        x.sendResponseHeaders(status,data.length);
        x.getResponseBody().write(data);
    }
    static void handle(HttpExchange x) throws Exception {
        String path=x.getRequestURI().getPath();
        boolean get=x.getRequestMethod().equals("GET");
        if(get && Set.of("/","/app.js","/style.css").contains(path)){
            String file=path.equals("/")?"index.html":path.substring(1);
            reply(x,200,path.equals("/")?"text/html":path.endsWith("js")?"text/javascript":"text/css",Files.readString(Path.of("web",file)));
            return;
        }
        x.getResponseHeaders().set("Cache-Control","no-store");
        String sid="";
        for(String cookie:x.getRequestHeaders().getOrDefault("Cookie",List.of()))
            for(String piece:cookie.split("; *"))if(piece.startsWith("rfstudio="))sid=piece.substring(9);
        sid=digest(sid);
        String body="";
        if(!get){
            check(x.getRequestMethod().equals("POST") && "application/json".equalsIgnoreCase(x.getRequestHeaders().getFirst("Content-Type")));
            byte[] b=x.getRequestBody().readNBytes(32769); check(b.length<=32768);body=new String(b,UTF_8);
        }
        try(var c=db()){
            if(!get && path.startsWith("/auth/")){
                if(path.equals("/auth/logout")){
                    sql(c,"DELETE FROM rf_sessions WHERE sid=?",sid).executeUpdate();
                    x.getResponseHeaders().set("Set-Cookie","rfstudio=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
                    reply(x,200,"application/json","{}");return;
                }
                if(path.equals("/auth/code")){
                    if(!enabled()){reply(x,400,"text/plain","Email recovery is off. Use your recovery key.");return;}
                    var m=json.fromJson(body,MailRequest.class);
                    check(m.name.matches("[A-Za-z0-9_]{3,40}"));
                    c.setAutoCommit(false);
                    var row=sql(c,"SELECT "+inbox+" FROM rf_accounts WHERE name=? FOR UPDATE",m.name).executeQuery();
                    if(row.next() && row.getString(1)!=null)issue(c,m.name,inbox+" reset",row.getString(1));
                    c.commit();reply(x,200,"application/json","{}");return;
                }
                record Credentials(String name,String password,String key){}
                var a=json.fromJson(body,Credentials.class);
                check(a.name.matches("[A-Za-z0-9_]{3,40}") && a.password.length()>=8 && a.password.getBytes(UTF_8).length<=72);
                String key=token(),session=token();
                c.setAutoCommit(false);
                if(path.equals("/auth/register")){
                    try{sql(c,"INSERT INTO rf_accounts(name,pass,recovery) VALUES(?,?,?)",a.name,encoder.encode(a.password),digest(key)).executeUpdate();}
                    catch(SQLException ex){c.rollback();reply(x,409,"text/plain","Choose another username.");return;}
                }else if(path.equals("/auth/otp")){
                    check(enabled());
                    var row=sql(c,"SELECT "+inbox+" FROM rf_accounts WHERE name=? FOR UPDATE",a.name).executeQuery();
                    check(row.next() && consume(c,a.name,inbox+" reset",a.key).equals(row.getString(1)));
                    sql(c,"UPDATE rf_accounts SET pass=?,recovery=? WHERE name=?",encoder.encode(a.password),digest(key),a.name).executeUpdate();
                    sql(c,"DELETE FROM rf_sessions WHERE account=?",a.name).executeUpdate();
                }else if(path.equals("/auth/reset")){
                    sql(c,"DELETE FROM rf_codes WHERE account=?",a.name).executeUpdate();
                    check(a.key!=null && a.key.length()==48);
                    check(sql(c,"UPDATE rf_accounts SET pass=?,recovery=? WHERE name=? AND recovery=?",encoder.encode(a.password),digest(key),a.name,digest(a.key)).executeUpdate()==1);
                    sql(c,"DELETE FROM rf_sessions WHERE account=?",a.name).executeUpdate();
                }else{
                    check(path.equals("/auth/login"));
                    var r=sql(c,"SELECT pass FROM rf_accounts WHERE name=? FOR UPDATE",a.name).executeQuery();
                    check(r.next() && encoder.matches(a.password,r.getString(1)));key="";
                }
                sql(c,"DELETE FROM rf_sessions WHERE expires<=? OR sid=?",now(),sid).executeUpdate();
                sql(c,"INSERT INTO rf_sessions VALUES(?,?,?)",digest(session),a.name,now()+43200000).executeUpdate();
                c.commit();
                var first=c.createStatement().executeQuery("SELECT name FROM rf_accounts ORDER BY seq LIMIT 1");if(first.next())admin=first.getString(1);
                x.getResponseHeaders().set("Set-Cookie","rfstudio="+session+"; HttpOnly; SameSite=Strict; Path=/; Max-Age=43200");
                reply(x,200,"application/json",json.toJson(Map.of("key",key)));return;
            }
            var auth=sql(c,"SELECT account FROM rf_sessions WHERE sid=? AND expires>?",sid,now()).executeQuery();
            if(!auth.next()){reply(x,401,"text/plain","Sign in again.");return;}
            String name=auth.getString(1);
            if(!get && path.equals("/inbox")){
                check(enabled());
                var m=json.fromJson(body,MailRequest.class);
                c.setAutoCommit(false);
                var row=sql(c,"SELECT pass FROM rf_accounts WHERE name=? FOR UPDATE",name).executeQuery();
                check(row.next() && m.password!=null && m.password.getBytes(UTF_8).length<=72 && encoder.matches(m.password,row.getString(1)));
                if(m.code==null){
                    check(m.email.length()<=254 && m.email.matches("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+[.][A-Za-z]{2,}"));
                    new InternetAddress(m.email,true).validate();
                    issue(c,name,inbox+" verify",m.email);
                }else{
                    String address=consume(c,name,inbox+" verify",m.code);
                    check(address.equals(m.email));
                    sql(c,"UPDATE rf_accounts SET "+inbox+"=? WHERE name=?",address,name).executeUpdate();
                }
                c.commit();reply(x,200,"application/json","{}");return;
            }
            if(get){
                check(Set.of("/jobs","/jobs.pdf","/jobs.csv").contains(path));
                var rows=new ArrayList<Map<String,Object>>();
                var deps=new HashMap<Long,List<Long>>();
                var links=sql(c,"SELECT child,parent FROM rf_edges WHERE child IN (SELECT id FROM rf_jobs WHERE account=? ORDER BY id DESC LIMIT 200)",name).executeQuery();
                while(links.next())deps.computeIfAbsent(links.getLong(1),k->new ArrayList<>()).add(links.getLong(2));
                var r=sql(c,"SELECT * FROM rf_jobs WHERE account=? ORDER BY id DESC LIMIT 200",name).executeQuery();
                while(r.next()){
                    var row=new HashMap<String,Object>();
                    for(String k:"id title kind priority retries attempts state due owner result history created".split(" "))row.put(k,r.getObject(k));
                    row.put("parents",deps.getOrDefault(r.getLong("id"),List.of()));rows.add(row);
                }
                Map<String,Object> data=Map.of("jobs",rows,"user",name,"admin",name.equals(admin),"workers",capacity,"busy",List.copyOf(busy),"email",Reports.ready(),"otp",enabled(),"demo",demo,"linked",sql(c,"SELECT name FROM rf_accounts WHERE name=? AND "+inbox+" IS NOT NULL",name).executeQuery().next());
                if(path.endsWith(".pdf")){
                    var bytes=Reports.pdf(data);
                    x.getResponseHeaders().set("Content-Type","application/pdf");
                    x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);
                }else if(path.endsWith(".csv")){
                    var csv=new StringBuilder("ID,Title,Task,State,Attempts,Priority\r\n");
                    for(var j:rows){
                        var title=j.get("title").toString().replaceAll("[\\p{Cntrl}]"," ").replace("\"","\"\"");
                        if(title.stripLeading().matches("^[=+@-].*"))title="'"+title;
                        csv.append("%s,\"%s\",%s,%s,%s,%s\r\n".formatted(j.get("id"),title,j.get("kind"),j.get("state"),j.get("attempts"),j.get("priority")));
                    }
                    reply(x,200,"text/csv",csv.toString());
                }else reply(x,200,"application/json",json.toJson(data));
                return;
            }
            if(path.equals("/workers")){
                check(name.equals(admin));int n=json.fromJson(body,Integer.class);check(n>=0 && n<=6);capacity=n;
            }else if(path.equals("/jobs")){
                Job j=json.fromJson(body,Job.class);
                check(!j.title.isBlank() && j.title.length()<=100 && j.payload.length()<=4000);
                check(Set.of("Recovery","Failure","Words","SHA-256","Email").contains(j.kind));
                if(j.kind.equals("Words")||j.kind.equals("Email"))check(!j.payload.isBlank());
                if(j.kind.equals("Email")||j.notifyMail)check(Reports.ready());
                check(j.priority>=1&&j.priority<=3&&j.retries>=0&&j.retries<=8&&j.delay>=0&&j.delay<=86400);
                int runs=j.runs==0?1:j.runs;
                check(runs>=1&&runs<=30&&(runs==1||j.every>=5&&j.every<=604800));
                long[] parents=j.parents==null?new long[0]:j.parents;
                check(parents.length<=12 && Arrays.stream(parents).distinct().count()==parents.length);
                c.setAutoCommit(false);
                for(long id:parents)check(sql(c,"SELECT 1 FROM rf_jobs WHERE id=? AND account=?",id,name).executeQuery().next());
                long start=now();
                // New jobs can only point to existing parents, so a cycle cannot form.
                for(int i=0;i<runs;i++){
                    var ins=c.prepareStatement("INSERT INTO rf_jobs(account,title,kind,payload,priority,retries,due,created,notify_mail) VALUES(?,?,?,?,?,?,?,?,?)",new String[]{"id"});
                    Object[] values={name,j.title,j.kind,j.payload,j.priority,j.retries,start+1000L*(j.delay+i*j.every),start,j.notifyMail?1:0};
                    for(int k=0;k<values.length;k++)ins.setObject(k+1,values[k]);
                    ins.executeUpdate();var keys=ins.getGeneratedKeys();keys.next();long id=keys.getLong(1);
                    for(long parent:parents)sql(c,"INSERT INTO rf_edges VALUES(?,?)",id,parent).executeUpdate();
                }
                c.commit();
            }else{
                check(path.matches("/jobs/[0-9]+/(retry|cancel)"));
                String update=path.endsWith("retry")?
                    "state='Queued', attempts=0,owner=NULL,result=NULL,history=history || 'Manual retry ' WHERE state IN ('Dead','Cancelled')":
                    "state='Cancelled' WHERE state IN ('Queued','Retrying')";
                check(sql(c,"UPDATE rf_jobs SET due=?, "+update+" AND id=? AND account=?",now(),Long.parseLong(path.split("/")[2]),name).executeUpdate()==1);
            }
            reply(x,200,"application/json","{}");
        }
    }
    public static void main(String[] args)throws Exception{
        setup();
        if(args.length==0 || !args[0].equals("worker")){
            int port=Integer.parseInt(System.getenv().getOrDefault("PORT","8080"));
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",port),0);
            server.createContext("/",x->{
                try{
                    String host=x.getRequestHeaders().getFirst("Host");
                    check(("localhost:"+port).equals(host)||("127.0.0.1:"+port).equals(host));
                    handle(x);
                }catch(Exception ex){
                    if(ex instanceof SQLException)ex.printStackTrace();
                    try{reply(x,ex instanceof SQLException?500:400,"text/plain","Check your details and try again.");}catch(Exception ignored){}
                }finally{x.close();}
            });
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();System.out.println("RetryFlow Studio   http://127.0.0.1:"+port);
        }
        Executors.newSingleThreadScheduledExecutor().scheduleWithFixedDelay(RetryFlow::dispatch,0,500,TimeUnit.MILLISECONDS);
    }
static class Reports {
    static boolean ready(){return System.getenv("SMTP_HOST")!=null && System.getenv("MAIL_TO")!=null;}
    static String send(String body)throws Exception{
        var env=System.getenv();
        if(!ready())throw new IllegalStateException("Configure SMTP first");
        return deliver(env.get("MAIL_TO"),"RetryFlow notification",body,null);
    }
    static String deliver(String address,String subject,String body,String html)throws Exception{
        var env=System.getenv();
        Properties p=new Properties();
        p.put("mail.smtp.host",env.get("SMTP_HOST"));
        p.put("mail.smtp.port",env.getOrDefault("SMTP_PORT","587"));
        for(String key:List.of("timeout","connectiontimeout","writetimeout"))p.put("mail.smtp."+key,"4500");
        if(!"true".equals(env.get("MAIL_TEST"))){
            p.put("mail.smtp.starttls.enable","true");
            p.put("mail.smtp.starttls.required","true");
            p.put("mail.smtp.ssl.checkserveridentity","true");
        }
        var msg=new MimeMessage(Session.getInstance(p));
        msg.setFrom(new InternetAddress(env.getOrDefault("MAIL_FROM","demo@retryflow.test")));
        msg.setRecipient(Message.RecipientType.TO,new InternetAddress(address));
        msg.setSubject(subject);
        if(html==null)msg.setText(body,"UTF-8");
        else{
            var parts=new MimeMultipart("alternative");
            var plain=new MimeBodyPart();plain.setText(body,"UTF-8");parts.addBodyPart(plain);
            var rich=new MimeBodyPart();rich.setText(html,"UTF-8","html");parts.addBodyPart(rich);
            msg.setContent(parts);
        }
        if(env.containsKey("SMTP_USER"))Transport.send(msg,env.get("SMTP_USER"),env.get("SMTP_PASSWORD"));
        else Transport.send(msg);
        return "Accepted by SMTP server";
    }
    @SuppressWarnings("unchecked")
    static byte[] pdf(Map<String,Object> data)throws Exception{
        var jobs=(List<Map<String,Object>>)data.get("jobs");
        try(var doc=new PDDocument();var out=new java.io.ByteArrayOutputStream()){
            var font=new PDType1Font(Standard14Fonts.FontName.COURIER);
            for(int i=0;i<Math.max(1,jobs.size());i+=36){
                var page=new PDPage();doc.addPage(page);
                try(var stream=new PDPageContentStream(doc,page)){
                    stream.beginText();stream.setFont(font,15);stream.newLineAtOffset(36,740);
                    stream.showText("RetryFlow / "+data.get("user")+" / Page "+(i/36+1));
                    stream.setFont(font,9);stream.setLeading(18);stream.newLine();
                    stream.showText("Generated "+java.time.Instant.now()+"    Latest "+jobs.size()+" jobs");
                    stream.newLine();stream.newLine();
                    stream.showText("ID       STATE       ATTEMPTS   TASK        TITLE");
                    for(var j:jobs.subList(i,Math.min(i+36,jobs.size()))){
                        stream.newLine();
                        stream.showText(String.format("%-8s %-11s %-10s %-11s %.48s",j.get("id"),j.get("state"),j.get("attempts"),j.get("kind"),j.get("title")).replaceAll("[^ -~]","?"));
                    }
                    stream.endText();
                }
            }
            doc.save(out);return out.toByteArray();
        }
    }
}

}
