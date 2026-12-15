package com.sheetflow;

import com.sheetflow.SecurityConfig.SubjectAccess;
import com.sheetflow.excel.ExcelEngine;
import com.sheetflow.excel.ExcelEngine.Report;
import com.sheetflow.excel.WorkbookView;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
class Workbench {
    private static final Logger LOG = LoggerFactory.getLogger(Workbench.class);
    private static final String PROFILE = "SELECT p.*,s.code,s.active FROM profile_version p JOIN subject s ON s.id=p.subject_id";
    private static final String BATCH = "SELECT b.*,p.subject_name,p.version_no,p.rules_json,s.code FROM batch b "
            + "JOIN profile_version p ON p.id=b.profile_id JOIN subject s ON s.id=p.subject_id";
    private static final Set<String> COLUMN_KEYS = Set.of("ar.group", "ar.customer", "ar.name", "ar.contract", "ar.amount",
            "ar.received", "ar.balance", "ar.invoiced", "ar.shipDate", "ar.zone", "ar.model", "ledger.customer", "ledger.contract", "ledger.amount",
            "ledger.account", "ledger.date", "ledger.text", "ledger.type", "ledger.voucher", "ledger.reversal");
    private final AuditService audit;
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper json;
    private final SubjectAccess access;
    private final Path root;
    private final ExcelEngine excel = new ExcelEngine();

    Workbench(JdbcTemplate db, ObjectMapper json, SubjectAccess access,
              @Value("${sheetflow.data-root}") String path, AuditService audit) throws IOException {
        this.audit=audit;

        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
        this.json = json;
        this.access = access;
        this.root = Files.createDirectories(Path.of(path).toAbsolutePath().normalize());
    }

    record ProfileView(long id, String subjectCode, String subjectName, String title, int version,
                       String address, String contact, boolean logoAvailable, boolean templateAvailable,
                       String accounts, String columns,boolean active,String templateMode,String rules) {}
    private record Profile(ProfileView view, long subjectId, String logoKey, String templateKey, String mode, String anchors,String templateDigest) {}

    byte[] publishedTemplate(Authentication actor, long profileId, String mode) throws IOException {
        var version = profile(profileId);
        access.requirePublisher(actor, version.view().subjectCode());
        if (!mode.equals(version.mode()) || version.templateKey() == null) throw bad("当前版本没有可预览的模板");
        byte[] bytes = Files.readAllBytes(artifact(version.templateKey()));
        if ("JXLS_3".equals(mode) && !digest(bytes).equals(version.templateDigest())) throw bad("模板与发布版本不一致");
        return bytes;
    }

    void requireTemplatePublisher(Authentication actor, long profileId) {
        access.requirePublisher(actor, profile(profileId).view().subjectCode());
    }
    record BatchView(UUID id, String subjectName, long profileId, int version, LocalDate cutoff,
                     String status, Instant createdAt, Report report, String businessNo, String remark,
                     String createdBy, String subjectCode, Integer eligibleCount, Integer letterCount,
                     String eligibleAmount, boolean allOrNothing) {}
    private record Batch(BatchView view, String subjectCode, String artifactKey) {}

    List<ProfileView> profiles(Authentication actor) {
        var codes = subjectCodes(actor, true);
        if (codes.isEmpty()) return List.of();
        return named.query(PROFILE + " WHERE s.code IN (:codes) AND p.version_no=(SELECT MAX(v.version_no) FROM profile_version v WHERE v.subject_id=p.subject_id) ORDER BY s.code",
                Map.of("codes", codes), (r, i) -> readProfile(r).view());
    }

    Object permissions(Authentication actor){
        var groups=access.groups(actor);
        return Map.of("operators",subjectCodes(groups,"operator").stream().sorted().toList(),
                "publishers",subjectCodes(groups,"publisher").stream().sorted().toList());
    }
    List<ProfileView> versions(Authentication actor,long id){var p=profile(id); access.requirePublisher(actor,p.view.subjectCode());return db.query(PROFILE+" WHERE p.subject_id=? ORDER BY p.version_no DESC",(r,i)->readProfile(r).view,p.subjectId);}
    Object subjects(Authentication actor){
        access.requireAdmin(actor);
        return db.query("""
                SELECT s.id,s.code,
                  (SELECT p.subject_name FROM profile_version p WHERE p.subject_id=s.id ORDER BY version_no DESC LIMIT 1),
                  (SELECT COUNT(DISTINCT f.name) FROM flow_template f WHERE f.subject_id=s.id),
                  (SELECT COUNT(*) FROM app_user u WHERE u.enabled=TRUE AND (u.role='ADMIN' OR u.all_subjects=TRUE
                      OR EXISTS (SELECT 1 FROM app_user_subject a WHERE a.user_id=u.id AND a.subject_id=s.id)))
                FROM subject s ORDER BY s.code
                """,(r,i)->Map.of("id",r.getLong(1),"code",r.getString(2),"name",java.util.Objects.toString(r.getString(3),r.getString(2)),
                        "templateCount",r.getLong(4),"userCount",r.getLong(5)));
    }
    @Transactional public void addSubject(Authentication actor,String code,String name){
        access.requireAdmin(actor);
        if(!code.matches("[A-Z0-9_-]{1,32}"))throw bad("主体编码必须为大写字母、数字、横线或下划线");name=text(name,100,true);
        try{db.update("INSERT INTO subject(code) VALUES(?)",code);}catch(org.springframework.dao.DuplicateKeyException ex){throw conflict("主体编码已存在");}
        db.update("INSERT INTO profile_version(subject_id,version_no,subject_name,title,address,contact,accounts,columns_json) SELECT id,1,?,'应收往来询证函','','','1122010020,2204010020',JSON_OBJECT() FROM subject WHERE code=?",name,code);audit.record(actor,code,"SUBJECT_CREATE",code,"");
    }
    ExcelEngine.Sample headers(Authentication actor,long id,String kind,byte[] file,boolean setting)throws IOException{ProfileView p=profile(id).view; if(setting)access.requirePublisher(actor,p.subjectCode);else access.requireOperator(actor,p.subjectCode);if(!Set.of("ar","ledger","auto").contains(kind))throw bad("无效底稿类型");try{return excel.inspect(new ByteArrayInputStream(file),kind,columnMap(p.columns));}catch(IOException e){throw bad("无法识别样本，请分别选择对应槽位并检查 XLSX 格式");}}
    Path logo(Authentication actor, long id) {
        Profile p = profile(id);
        if (!access.canSeeProfile(actor, p.view().subjectCode()) || p.logoKey() == null) throw missing();
        return artifact(p.logoKey());
    }

    @Transactional(rollbackFor = IOException.class)
    public ProfileView publish(Authentication actor, long id, String name, String title, String address, String contact,
                               String accounts, String columns, byte[] logo, byte[] template) throws IOException {
        return publishMode(actor,id,name,title,address,contact,accounts,columns,logo,template,null,null);
    }

    @Transactional(rollbackFor = IOException.class)
    public ProfileView publishMode(Authentication actor, long id, String name, String title, String address, String contact,
                               String accounts, String columns, byte[] logo, byte[] template, String requestedMode,String rules) throws IOException {
        Profile p = profile(id);
        access.requirePublisher(actor, p.view().subjectCode());
        String mode = requestedMode == null ? p.mode() : requestedMode;
        if (!Set.of("LEGACY", "ANCHOR_V1","JXLS_3").contains(mode) || !mode.equals(p.mode()) && template == null) throw bad("请选择要发布的模板");
        String anchors = p.anchors();
        rules=rules==null?p.view.rules():toJson(ruleMap(rules));
        name = text(name, 100, true);
        title = text(title, 120, true);
        address = text(address, 240, false);
        contact = text(contact, 120, false);
        accounts = accountSet(text(accounts, 900, true)).stream().sorted().collect(Collectors.joining(","));
        columns = toJson(columnMap(columns));
        byte[] cleanLogo = logo == null ? null : cleanPng(logo);
        if (template != null) {
            try {
                if (mode.equals("JXLS_3")) {
                    var check=com.sheetflow.excel.JxlsTemplate.validate(template);
                    if(!check.isValid()) throw bad("模板未通过校验，请核对字段、批注及零行/多行样张");
                    anchors=toJson(check);
                } else if (mode.equals("ANCHOR_V1")) {
                    var check = com.sheetflow.excel.AnchorTemplate.validate(template);
                    if (!check.isValid()) throw bad("模板校验未通过，请先查看锚点报告");
                    com.sheetflow.excel.AnchorTemplate.preview(template);
                    anchors = toJson(check);
                } else { excel.validateTemplate(new ByteArrayInputStream(template)); anchors=null; }
            }
            catch (IOException | IllegalArgumentException e) { throw bad("模板不符合内测版模板要求"); }
        }
        db.queryForObject("SELECT id FROM subject WHERE id=? FOR UPDATE", Long.class, p.subjectId());
        Integer last = db.queryForObject("SELECT version_no FROM profile_version WHERE subject_id=? ORDER BY version_no DESC LIMIT 1 FOR UPDATE", Integer.class, p.subjectId());
        if (last == null || last != p.view().version()) throw conflict("方案已更新，请刷新后再发布");
        String logoKey = cleanLogo == null ? p.logoKey() : store(".png", out -> out.write(cleanLogo));
        String templateKey = template == null ? p.templateKey() : store(".xlsx", out -> out.write(template));
        db.update("INSERT INTO profile_version (subject_id,version_no,subject_name,title,address,contact,accounts,columns_json,logo_key,template_key,template_mode,anchors_json,rules_json,template_sha256) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                p.subjectId(), last + 1, name, title, address, contact, accounts, columns, logoKey, templateKey, mode, anchors,rules,mode.equals("JXLS_3")?(template==null?p.templateDigest():digest(template)):null);
        ProfileView created = one(db.query(PROFILE + " WHERE p.subject_id=? AND p.version_no=?", (r,i) -> readProfile(r), p.subjectId(), last + 1)).view();
        audit(actor, p.view().subjectCode(), "PUBLISH_PROFILE", Long.toString(created.id()));
        return created;
    }

    private Report process(byte[] ar, byte[] ledger, Map<String,String> columns, Set<String> accounts,
                           Map<String,Boolean> rules, boolean jxls) {
        try {
            return excel.preview(new ByteArrayInputStream(ar), new ByteArrayInputStream(ledger), columns, accounts,
                    rules.getOrDefault("warnBalance", false), rules.getOrDefault("blockUnmatched", false),
                    jxls, ExcelEngine.Processing.from(rules));
        } catch (ExcelEngine.HeaderMismatch e) {
            throw new MappingRequired(e);
        } catch (IOException | IllegalArgumentException e) {
            throw bad("无法解析输入工作簿，请检查文件、表头和格式");
        }
    }

    record TrialContract(int row, String contract, String amount, String received, String balance, String invoiced, String shipDate) {}
    record TrialPosting(int row, String contract, String date, String account, String type, String amount, String text) {}
    record Trial(int groups, int blocked, boolean batchBlocked, int issueCount, List<ExcelEngine.Issue> issues,
                 String group, String customer, int arRows, int ledgerRows, String balance, String net, WorkbookView book,
                 List<TrialContract> contracts, List<TrialPosting> postings) {}

    Trial trial(Authentication actor, long id, String name, LocalDate cutoff, byte[] ar, byte[] ledger,
                String columns, String accounts, String config, byte[] template) throws IOException {
        var profile = profile(id).view();
        access.requirePublisher(actor, profile.subjectCode());
        if (cutoff.getYear() < 1900 || cutoff.getYear() > 9999) throw bad("截止日超出支持范围");
        var rules = ruleMap(config);
        boolean builtIn = ar == null && ledger == null;
        if (!builtIn && (ar == null || ledger == null)) throw bad("请同时选择底稿和明细账");
        var report = process(builtIn ? sample("trial-ar") : ar, builtIn ? sample("trial-ledger") : ledger,
                builtIn ? Map.of() : columnMap(columns), accountSet(text(accounts, 900, true)), rules, true);
        var letters = report.letters();
        int blocked = (int) letters.stream().filter(ExcelEngine.Letter::blocked).count();
        boolean batchBlocked = blocked > 0 && rules.getOrDefault("allOrNothing", false);
        var first = letters.stream().filter(l -> !l.blocked()).findFirst().orElse(null);
        WorkbookView book = null;
        if (first != null && !batchBlocked) {
            try {
                book = WorkbookView.trial(template, first, profile.subjectCode(), text(name, 100, true), cutoff);
            } catch (IOException | IllegalArgumentException e) {
                throw bad("无法填入试算结果，请核对模板标注和金额精度");
            }
        }
        return new Trial(letters.size(), blocked, batchBlocked, report.issues().size(), report.issues().stream().limit(10).toList(),
                first == null ? null : first.group(), first == null ? null : first.name(),
                first == null ? 0 : first.arLines().size(), first == null ? 0 : first.ledgerRows(),
                first == null ? null : first.balance().toPlainString(), first == null ? null : first.ledgerNet().toPlainString(), book,
                book == null ? List.of() : first.arLines().stream().limit(10).map(r -> new TrialContract(r.row(),
                        r.contract(), r.amount().toPlainString(), r.received().toPlainString(), r.balance().toPlainString(),
                        r.invoiced() == null ? null : r.invoiced().toPlainString(), r.shipDate())).toList(),
                book == null ? List.of() : first.ledgerLines().stream().limit(10).map(r -> new TrialPosting(r.row(),
                        r.contract(), r.date(), r.account(), r.type(), r.amount().toPlainString(), r.text())).toList());
    }

    @Transactional
    public BatchView create(Authentication actor, long id, LocalDate cutoff, byte[] ar, byte[] ledger,String remark,String mapping) {
        Profile selected=profile(id); ProfileView p = selected.view();
        access.requireOperator(actor, p.subjectCode());
        if (cutoff == null || cutoff.getYear() < 1900 || cutoff.getYear() > 9999) throw bad("截止日超出支持范围");
        if(!p.active()) throw conflict("主体已停用");
        var overrides=new java.util.HashMap<>(columnMap(p.columns())); var adhoc=columnMap(mapping); overrides.putAll(adhoc);
        var rules=ruleMap(p.rules()); remark=text(remark,240,false);
        Report report = process(ar, ledger, overrides, accountSet(p.accounts()), rules, "JXLS_3".equals(selected.mode()));
        UUID bid = UUID.randomUUID();
        LocalDate day=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        db.update("INSERT INTO batch_sequence(subject_id,business_day,seq) VALUES(?,?,1) ON DUPLICATE KEY UPDATE seq=seq+1",selected.subjectId(),day);
        int seq=db.queryForObject("SELECT seq FROM batch_sequence WHERE subject_id=? AND business_day=? FOR UPDATE",Integer.class,selected.subjectId(),day);
        String number=p.subjectCode()+"-"+day.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE)+"-"+String.format(java.util.Locale.ROOT,"%02d",seq);
        db.update("INSERT INTO batch (id,profile_id,cutoff,status,ar_sha256,ledger_sha256,report_json,business_no,remark,created_by,eligible_count,letter_count,eligible_amount,mapping_json) VALUES (?,?,?,'PREVIEW',?,?,?,?,?,?,?,?,?,?)",
                bid.toString(), id, cutoff, digest(ar), digest(ledger), toJson(report),number,remark,access.actorId(actor),report.letters().stream().filter(l->!l.blocked()).count(),report.letters().size(),report.eligibleTotal(),toJson(adhoc));
        audit(actor, p.subjectCode(), "PREVIEW", bid.toString());
        return find(actor, bid).view();
    }

    static final class MappingRequired extends RuntimeException {final ExcelEngine.Sample sample;MappingRequired(ExcelEngine.HeaderMismatch e){super(e.getMessage());sample=e.sample;}}
    List<BatchView> batches(Authentication actor,String subject,String status,String keyword) {
        var codes = subjectCodes(actor, false);
        if (codes.isEmpty()) return List.of();
        // 列表不重复传送整批逐行数据，详情接口按需加载。
        String heads = BATCH.replace("b.*", "b.id,b.profile_id,b.cutoff,b.status,b.created_at,b.artifact_key,b.business_no,b.remark,b.created_by,b.eligible_count,b.letter_count,b.eligible_amount");
        var params=new java.util.HashMap<String,Object>();params.put("codes",codes);String where=" WHERE s.code IN (:codes)";
        if(subject!=null&&!subject.isBlank()){where+=" AND s.code=:subject";params.put("subject",subject);} if(status!=null&&!status.isBlank()){where+=" AND b.status=:status";params.put("status",status);} if(keyword!=null&&!keyword.isBlank()){where+=" AND (LOCATE(:q,b.business_no)>0 OR LOCATE(:q,b.remark)>0)";params.put("q",text(keyword,240,false));}
        return named.query(heads + where+" ORDER BY b.created_at DESC,b.id DESC LIMIT 100", params,
                (r,i) -> readBatch(r, false).view());
    }

    BatchView detail(Authentication actor, UUID id) { return find(actor, id).view(); }

    @Transactional(rollbackFor = IOException.class)
    public BatchView generate(Authentication actor, UUID id) throws IOException {
        Batch b = find(actor, id);
        db.queryForObject("SELECT id FROM batch WHERE id=? FOR UPDATE", String.class, id.toString());
        // 当前读避免并发请求用事务旧快照重复生成。
        b = one(db.query(BATCH + " WHERE b.id=? FOR UPDATE", (r,i) -> readBatch(r, true), id.toString()));
        if ("GENERATED".equals(b.view().status())) return b.view();
        BatchView v = b.view();
        if (v.report().letters().stream().allMatch(letter -> letter.blocked())) throw conflict("没有可生成的试跑函件");
        if (v.allOrNothing() && v.report().letters().stream().anyMatch(letter -> letter.blocked())) {
            throw conflict("此方案要求整批通过才能生成");
        }
        Profile p = profile(v.profileId());
        String key = store(".zip", out -> {
            try (var template = p.templateKey() == null ? null : Files.newInputStream(artifact(p.templateKey()))) {
                if ("JXLS_3".equals(p.mode())) {
                    if(template==null)throw new IOException("锁定方案缺少模板");byte[] bytes=template.readAllBytes();
                    if(!digest(bytes).equals(p.templateDigest()))throw new IOException("模板文件与锁定版本不一致");
                    excel.renderJxls(v.report(),p.view().subjectCode(),p.view().subjectName(),v.businessNo(),v.cutoff(),bytes,out);return;
                }
                if ("ANCHOR_V1".equals(p.mode())) {
                    if (template == null) throw new IOException("锁定方案缺少模板");
                    excel.renderAnchored(v.report(),p.view().subjectName(),v.cutoff(),template.readAllBytes(),out); return;
                }
                byte[] logo = p.logoKey() == null ? null : Files.readAllBytes(artifact(p.logoKey()));
                excel.render(v.report(), p.view().subjectName(), p.view().title(), p.view().address(), p.view().contact(), v.cutoff(), template, logo, out);
            }
        });
        db.update("UPDATE batch SET status='GENERATED',artifact_key=? WHERE id=?", key, id.toString());
        audit(actor, b.subjectCode(), "GENERATE_TEST", id.toString());
        return find(actor,id).view();
    }

    Path download(Authentication actor, UUID id) {
        Batch b = find(actor, id);
        if (!"GENERATED".equals(b.view().status()) || b.artifactKey() == null) throw missing();
        Path file = artifact(b.artifactKey());
        audit(actor, b.subjectCode(), "DOWNLOAD_TEST", id.toString());
        return file;
    }

    byte[] export(Authentication actor,UUID id,String kind)throws IOException {
        if(kind.equals("register")){try(var zip=new java.util.zip.ZipFile(download(actor,id).toFile())){var e=zip.getEntry("发函台账.xlsx");if(e==null)e=zip.getEntry("测试发函台账.xlsx");if(e==null||e.getSize()<0||e.getSize()>10_000_000)throw missing();try(var in=zip.getInputStream(e)){return in.readAllBytes();}}}
        if(!kind.equals("issues"))throw missing();var report=find(actor,id).view.report();try(var w=new org.apache.poi.xssf.usermodel.XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var s=w.createSheet("异常明细");var h=s.createRow(0);var labels=List.of("规则","来源","工作表","原始行号","说明");for(int i=0;i<labels.size();i++)h.createCell(i).setCellValue(labels.get(i));
            int n=1;for(var issue:report.issues()){var r=s.createRow(n++);r.createCell(0).setCellValue(issue.rule());r.createCell(1).setCellValue(issue.source());r.createCell(2).setCellValue(issue.sheet());r.createCell(3).setCellValue(issue.row());r.createCell(4).setCellValue(issue.message());}s.setColumnWidth(4,80*256);w.write(out);return out.toByteArray();}
    }

    byte[] sample(String kind) throws IOException {
        if (!Set.of("ar", "ledger", "trial-ar", "trial-ledger").contains(kind)) throw missing();
        return excel.sample(kind);
    }

    private Set<String> subjectCodes(Authentication actor, boolean includePublisher) {
        var groups=access.groups(actor);
        var codes=subjectCodes(groups,"operator");
        if(includePublisher)codes.addAll(subjectCodes(groups,"publisher"));
        return codes;
    }
    private Set<String> subjectCodes(Set<String> groups,String permission){
        return groups.stream().map(g -> g.split(":", -1))
                .filter(p -> p.length == 3 && (p[0].equals("sheetflow") || p[0].equals("xzf")) && p[1].matches("[A-Z0-9_-]{1,32}")
                        && p[2].equals(permission))
                .map(p -> p[1]).collect(Collectors.toSet());
    }

    private Batch find(Authentication actor, UUID id) {
        Set<String> codes = subjectCodes(actor, false);
        if (codes.isEmpty()) throw missing();
        return one(named.query(BATCH + " WHERE b.id=:id AND s.code IN (:codes)", Map.of("id", id.toString(), "codes", codes),
                (r,i) -> readBatch(r, true)));
    }

    private Profile profile(long id) { return one(db.query(PROFILE + " WHERE p.id=?", (r,i) -> readProfile(r), id)); }
    private static Profile readProfile(ResultSet r) throws SQLException {
        String logo = r.getString("logo_key"), template = r.getString("template_key");
        return new Profile(new ProfileView(r.getLong("id"), r.getString("code"), r.getString("subject_name"), r.getString("title"),
                r.getInt("version_no"), r.getString("address"), r.getString("contact"), logo != null, template != null,
                r.getString("accounts"), r.getString("columns_json"),r.getBoolean("active"),r.getString("template_mode"),r.getString("rules_json")), r.getLong("subject_id"), logo, template, r.getString("template_mode"), r.getString("anchors_json"), r.getString("template_sha256"));
    }
    private Batch readBatch(ResultSet r, boolean details) throws SQLException {
        Report report = null;
        if (details) {
            try { report = json.readValue(r.getString("report_json"), Report.class); }
            catch (JsonProcessingException e) { throw new SQLException("无法读取批次报告", e); }
        }
        return new Batch(new BatchView(UUID.fromString(r.getString("id")), r.getString("subject_name"), r.getLong("profile_id"),
                r.getInt("version_no"), r.getObject("cutoff", LocalDate.class), r.getString("status"),
                r.getTimestamp("created_at").toInstant(), report, r.getString("business_no"), r.getString("remark"),
                r.getString("created_by"), r.getString("code"), r.getObject("eligible_count", Integer.class),
                r.getObject("letter_count", Integer.class), r.getString("eligible_amount"),
                Boolean.TRUE.equals(ruleMap(r.getString("rules_json")).get("allOrNothing"))),
                r.getString("code"), r.getString("artifact_key"));
    }

    private void audit(Authentication actor, String subject, String action, String object) {
        db.update("INSERT INTO audit_event (actor,subject_code,action_code,object_id) VALUES (?,?,?,?)", access.actorId(actor), subject, action, object);
    }

    @FunctionalInterface private interface Writer { void write(java.io.OutputStream stream) throws IOException; }
    private String store(String suffix, Writer writer) throws IOException {
        String key = UUID.randomUUID() + suffix;
        Path target = root.resolve(key), temp = Files.createTempFile(root, ".part-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp)) { writer.write(output); }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    // 仅在明确回滚时清理，提交结果未知不得删除可能已登记的原件。
                    if (status == STATUS_ROLLED_BACK) {
                        try { Files.deleteIfExists(target); }
                        catch (IOException e) { LOG.warn("无法清理回滚产生的文件 {}", key); }
                    }
                }
            });
            return key;
        } finally { Files.deleteIfExists(temp); }
    }
    private Path artifact(String key) {
        if (!key.matches("[0-9a-f-]{36}\\.(zip|png|xlsx)")) throw missing();
        Path p = root.resolve(key);
        if (!Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw missing();
        return p;
    }

    private static byte[] cleanPng(byte[] bytes) throws IOException {
        if (bytes.length < 24 || bytes.length > 1024 * 1024 || !HexFormat.of().formatHex(bytes, 0, 8).equals("89504e470d0a1a0a"))
            throw bad("Logo 只接受不超过 1 MB 的有效 PNG");
        var buf = java.nio.ByteBuffer.wrap(bytes);
        int width = buf.getInt(16), height = buf.getInt(20);
        if (width < 1 || height < 1 || width > 1200 || height > 1200) throw bad("Logo 宽高不能超过 1200 像素");
        try {
            var image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) throw bad("无法解码 PNG");
            var out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", out) || out.size() > 2 * 1024 * 1024) throw bad("Logo 处理后过大");
            return out.toByteArray();
        } catch (IOException e) { throw bad("无法解码 PNG"); }
    }
    private Map<String,Boolean> ruleMap(String value){if(value==null||value.isBlank())return Map.of();try{var node=json.readTree(value);if(!node.isObject()||value.length()>600)throw bad("规则配置无效");var m=new java.util.HashMap<String,Boolean>();var it=node.fields();while(it.hasNext()){var e=it.next();if(!Set.of("warnBalance","blockUnmatched","allOrNothing","sumInvoices","disableTextMatch","keepLedgerRows").contains(e.getKey())||!e.getValue().isBoolean())throw bad("未知规则或规则值无效");m.put(e.getKey(),e.getValue().booleanValue());}return m;}catch(JsonProcessingException e){throw bad("规则 JSON 无效");}}
    private Map<String,String> columnMap(String value) {
        if (value == null || value.isBlank()) return Map.of();
        if (value.length() > 4000) throw bad("表头配置过长");
        try {
            Map<String,String> map = json.readValue(value, new TypeReference<>() {});
            if (map == null || map.entrySet().stream().anyMatch(e -> !COLUMN_KEYS.contains(e.getKey()) || e.getValue() == null
                    || e.getValue().isBlank() || e.getValue().length() > 80)) throw bad("表头映射包含不支持的字段或空表头");
            return Map.copyOf(map);
        } catch (JsonProcessingException e) { throw bad("表头映射必须为 JSON 对象"); }
    }
    private static Set<String> accountSet(String v) {
        var accounts = Arrays.stream(v.split(",", -1)).map(String::strip).collect(Collectors.toUnmodifiableSet());
        if (accounts.isEmpty() || accounts.stream().anyMatch(a -> !a.matches("[A-Za-z0-9_-]{1,24}"))) throw bad("请填写有效科目，以英文逗号分隔");
        return accounts;
    }
    private String toJson(Object o) {
        try { return json.writeValueAsString(o); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法序列化业务结果", e); }
    }
    private static String text(String s, int max, boolean required) {
        s = s == null ? "" : s.strip();
        if ((required && s.isEmpty()) || s.length() > max || s.chars().anyMatch(Character::isISOControl)) throw bad("文本字段为空、过长或含控制字符");
        return s;
    }
    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static <T> T one(List<T> items) { return items.stream().findFirst().orElseThrow(Workbench::missing); }
    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg); }
    private static ResponseStatusException conflict(String msg) { return new ResponseStatusException(HttpStatus.CONFLICT, msg); }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "资源不存在或无权访问"); }
}
