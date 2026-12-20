package com.aiops.version;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.FileStorageService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostSummaryRow;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 文件副本留在平台持久化目录，不放在被管理主机的业务目录里。 */
@Service
public class FileVersionService {
    public record Policy(boolean enabled, List<String> paths) {}
    public record Version(String id, Long hostId, String createdAt, String operator, Long sessionId,
                          String source, String note, List<String> paths, int files, long bytes,
                          List<String> missing, String fingerprint, String archiveSha256) {}
    public record State(Policy policy, List<Version> versions, boolean canWrite, Map<String, String> versionStatuses, String pendingRestoreAuditId, String unconfirmedRestoreId) {}
    public record RestoreResult(Version version, boolean auditPending) {}
    private record RestoreAudit(Version version, String operationId, String operator) {}
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FileVersionService.class);
    private static final int MAX_ARCHIVE = 70 * 1024 * 1024;
    private static final int MAX_VERSIONS = 50;
    private static final long MAX_STORAGE = 2L * 1024 * 1024 * 1024;
    private static final String SOURCE = "FILE_VERSION";
    private final Object[] locks = new Object[64];
    private final HostService hosts;
    private final DeployGrantService grants;
    private final UserRepositories.UserRepo users;
    private final SshExecutor ssh;
    private final AuditQueryService audit;
    private final ObjectMapper json;
    private final Path root;
    private final String helper;

    public FileVersionService(HostService hosts, DeployGrantService grants, UserRepositories.UserRepo users,
                              SshExecutor ssh, AuditQueryService audit, ObjectMapper json, FileStorageService storage) {
        this.hosts = hosts; this.grants = grants; this.users = users; this.ssh = ssh; this.audit = audit; this.json = json;
        root = storage.root().resolve(".file-versions");
        for (int i = 0; i < locks.length; i++) locks[i] = new Object();
        try (var input = FileVersionService.class.getResourceAsStream("/remote/file_version_helper.py")) {
            if (input == null) throw new IllegalStateException("缺少文件版本助手");
            helper = Base64.getEncoder().encodeToString(input.readAllBytes());
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public State state(Long hostId, String operator) {
        Host host = require(hostId, operator, false);
        synchronized (lock(hostId)) {
            List<Version> versions = list(hostId);
            return new State(policy(hostId), versions, canWrite(host, operator), statuses(hostId, versions), restoreId(hostId, "restore-audit.json"), restoreId(hostId, "restore-attempt.json"));
        }
    }

    public State configure(Long hostId, String operator, Policy form) {
        Host host = require(hostId, operator, true);
        List<String> paths = validatePaths(form == null ? null : form.paths());
        if (form.enabled() && paths.isEmpty()) throw new BizException(400, "请先添加保护路径");
        synchronized (lock(hostId)) {
            Policy previous = policy(hostId);
            if (form.enabled() && (!previous.enabled() || !previous.paths().equals(paths))) {
                capture(host, operator, null, "BASELINE", "开启保护时基线", paths);
                require(hostId, operator, true);
            }
            writeJson(directory(hostId).resolve("policy.json"), new Policy(form.enabled(), paths));
            record(host, operator, "设置文件保护", true, form.enabled() ? String.join("、", paths) : "已暂停自动保护");
            List<Version> versions = list(hostId);
            return new State(policy(hostId), versions, true, statuses(hostId, versions), restoreId(hostId, "restore-audit.json"), restoreId(hostId, "restore-attempt.json"));
        }
    }

    public Version create(Long hostId, String operator, String note) {
        Host host = require(hostId, operator, true);
        synchronized (lock(hostId)) {
            return capture(host, operator, null, "MANUAL", safeNote(note), policy(hostId).paths());
        }
    }

    public record ProtectionCheck(boolean ready, Long hostId, String message) {}

    // 个人默认模式覆盖账号可变更的主机。只读资产不参与判断。
    public ProtectionCheck checkProtection(com.aiops.user.SysUser user) {
        boolean writable = false;
        for (HostSummaryRow host : hosts.listVisibleSummaries(user.getUsername())) {
            if (!grants.canMakeChanges(user, host.id())) continue;
            writable = true;
            if (!isProtectionEnabled(host.id())) {
                return new ProtectionCheck(false, host.id(), "请先为主机「" + host.name()
                    + "」配置备份路径并开启 AI 写入前自动备份。");
            }
        }
        return writable ? new ProtectionCheck(true, null, "")
            : new ProtectionCheck(false, null, "尚无可变更的主机，请先接入主机或申请运维权限。");
    }

    public void requireGlobalProtection() {
        var all = hosts.listEntities();
        if (all.isEmpty() || all.stream().anyMatch(host -> !isProtectionEnabled(host.getId()))) {
            throw new BizException(409, "设为全局默认前，须有主机且所有主机均已开启文件版本自动备份。");
        }
    }

    /** 检查主机是否已启用文件版本自动保护（开启且至少配置一条保护路径）。 */
    public boolean isProtectionEnabled(Long hostId) {
        if (hostId == null || hostId <= 0) return false;
        synchronized (lock(hostId)) {
            Policy p = policy(hostId);
            return p.enabled() && p.paths() != null && !p.paths().isEmpty();
        }
    }

    /** 与恢复使用同一把主机锁，避免平台内的恢复和 AI 变更互相覆盖。 */
    public <T> T beforeAiWrite(Host host, String operator, Long sessionId, Supplier<T> command) {
        return beforeAiWrite(host, operator, sessionId, false, command);
    }

    /**
     * @param requireEnabled true 时强制要求目标主机已开启文件版本自动保护（用于「全自动完全放行」模式），
     *                       未开启则直接拦截并拒绝执行变更。
     */
    public <T> T beforeAiWrite(Host host, String operator, Long sessionId, boolean requireEnabled, Supplier<T> command) {
        synchronized (lock(host.getId())) {
            Policy policy = policy(host.getId());
            if (!policy.enabled() || policy.paths() == null || policy.paths().isEmpty()) {
                if (requireEnabled) {
                    throw new BizException(409,
                        "主机「" + host.getName() + "」尚未开启文件版本自动保护。使用「全自动完全放行」模式执行变更前，必须先在「文件版本」页为该主机配置保护路径并开启自动保护。");
                }
                return command.get();
            }
            require(host.getId(), operator, true);
            capture(host, operator, sessionId, "AI", "AI 变更前", policy.paths());
            require(host.getId(), operator, true);
            return command.get();
        }
    }

    public RestoreResult restore(Long hostId, String operator, String id, String confirmation) {
        Host host = require(hostId, operator, true);
        if (!"恢复文件".equals(confirmation)) throw new BizException(400, "请确认恢复文件");
        synchronized (lock(hostId)) {
            try { repairAudits(host); } catch (IOException e) { throw new BizException(409, "无法补记文件版本审计，请稍后重试"); }
            RestoreAudit pending = readRestore(hostId, "restore-audit.json");
            if (pending != null) {
                if (!pending.version().id().equals(id)) throw new BizException(409, "上次恢复已完成，请先补记恢复审计");
                return new RestoreResult(pending.version(), !finishRestoreAudit(host, pending));
            }
            if (readRestore(hostId, "restore-attempt.json") != null) {
                throw new BizException(409, "上次恢复结果尚未确认，请先核对主机文件");
            }
            Version selected = version(hostId, id);
            Path archive = directory(hostId).resolve(id + ".zip");
            byte[] bytes = archiveBytes(archive);
            if (!sha(bytes).equals(selected.archiveSha256())) throw new BizException(409, "版本副本校验失败，不能恢复");
            // 当前文件也先保留。备份失败则不开始恢复。
            Version before = capture(host, operator, null, "BEFORE_RESTORE", "恢复前保护 · " + id, selected.paths(), id);
            require(hostId, operator, true);
            String remote = remotePath();
            String password = password(host);
            Path dir = directory(hostId);
            Path attempt = dir.resolve("restore-attempt.json");
            RestoreAudit receipt = new RestoreAudit(selected, before.id(), operator);
            try {
                helper(host, password, "prepare", remote, selected.paths());
                ssh.uploadFile(host, password, remote, new ByteArrayInputStream(bytes), bytes.length);
                writeJson(attempt, receipt);
                helper(host, password, "restore", remote, selected.paths());
            } catch (RuntimeException e) {
                try { record(host, operator, "恢复文件版本 " + id, false, e.getMessage()); }
                catch (RuntimeException auditError) { log.warn("主机 {} 恢复失败时审计不可写", hostId, auditError); }
                throw new BizException(409, "恢复未完成，可能已有部分文件恢复；恢复前副本已保留。" + e.getMessage());
            } finally { cleanup(host, password, remote); }
            try {
                Files.move(attempt, dir.resolve("restore-audit.json"), StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                log.warn("主机 {} 已恢复，未能更新本地恢复记录，尝试直接补记审计", hostId, e);
            }
            return new RestoreResult(selected, !finishRestoreAudit(host, receipt));
        }
    }

    public void retryRestoreAudit(Long hostId, String operator, String id) {
        Host host = require(hostId, operator, true);
        synchronized (lock(hostId)) {
            RestoreAudit pending = readRestore(hostId, "restore-audit.json");
            if (pending == null || !pending.operationId().equals(id)) return;
            if (!finishRestoreAudit(host, pending)) throw new BizException(503, "文件已恢复，恢复审计仍待补记");
        }
    }

    public void acknowledgeInterruptedRestore(Long hostId, String operator, String id) {
        Host host = require(hostId, operator, true);
        synchronized (lock(hostId)) {
            RestoreAudit attempt = readRestore(hostId, "restore-attempt.json");
            if (attempt == null || !attempt.operationId().equals(id)) return;
            String restored = restoreAction(attempt);
            if (audit.hasFileVersionAction(restored)) {
                if (!finishRestoreAudit(host, attempt)) throw new BizException(503, "恢复已确认，审计记录尚未清理");
                return;
            }
            String action = "核对中断的恢复 " + attempt.version().id() + " · 操作 " + id;
            if (!audit.hasFileVersionAction(action)) record(host, operator, action, true, "人工已核对，原恢复的执行结果未确认");
            try { Files.deleteIfExists(directory(hostId).resolve("restore-attempt.json")); }
            catch (IOException e) { throw new BizException(503, "核对已记录，请重试清理本地记录"); }
        }
    }

    private RestoreAudit readRestore(Long hostId, String fileName) {
        Path file = directory(hostId).resolve(fileName);
        if (!Files.exists(file)) return null;
        RestoreAudit receipt = readJson(file, RestoreAudit.class);
        checkId(receipt.operationId()); checkId(receipt.version().id());
        if (!hostId.equals(receipt.version().hostId())) throw new BizException(409, "恢复审计记录与主机不符");
        return receipt;
    }

    private String restoreId(Long hostId, String fileName) {
        RestoreAudit receipt = readRestore(hostId, fileName);
        return receipt == null ? null : receipt.operationId();
    }

    private static String restoreAction(RestoreAudit receipt) {
        return "恢复文件版本 " + receipt.version().id() + " · 操作 " + receipt.operationId();
    }

    private boolean finishRestoreAudit(Host host, RestoreAudit receipt) {
        String id = receipt.version().id();
        String action = restoreAction(receipt);
        try {
            if (!audit.hasFileVersionAction(action)) record(host, receipt.operator(), action, true, "已恢复");
            Path dir = directory(host.getId());
            if ("BEFORE_RESTORE".equals(receipt.version().source())) {
                Files.deleteIfExists(dir.resolve(id + ".json"));
                Files.deleteIfExists(dir.resolve(id + ".zip"));
            }
            Files.deleteIfExists(dir.resolve("restore-attempt.json"));
            Files.deleteIfExists(dir.resolve("restore-audit.json"));
            return true;
        } catch (RuntimeException | IOException e) {
            log.warn("主机 {} 的文件已恢复，操作 {} 待补记", host.getId(), receipt.operationId(), e);
            return false;
        }
    }

    public void delete(Long hostId, String operator, String id) {
        Host host = require(hostId, operator, true);
        synchronized (lock(hostId)) {
            try { repairAudits(host); } catch (IOException e) { throw new BizException(409, "无法补记文件版本审计，请稍后重试"); }
            checkId(id);
            Path dir = directory(hostId);
            if (!Files.exists(dir.resolve(id + ".json")) && !Files.exists(dir.resolve(id + ".zip")) && !Files.exists(dir.resolve(id + ".zip.tmp"))) throw new BizException(404, "版本不存在");
            try {
                Files.deleteIfExists(dir.resolve(id + ".json"));
                Files.deleteIfExists(dir.resolve(id + ".zip"));
                Files.deleteIfExists(dir.resolve(id + ".zip.tmp"));
                Files.deleteIfExists(dir.resolve(id + ".audit-pending"));
                record(host, operator, "删除文件版本 " + id, true, null);
            } catch (IOException e) { throw new BizException(500, "删除版本失败，请重试"); }
        }
    }

    public byte[] export(Long hostId, String operator, String id) {
        Host host = require(hostId, operator, true);
        synchronized (lock(hostId)) {
            try {
                repairAudits(host);
                version(hostId, id);
                Path dir = directory(hostId);
                ByteArrayOutputStream result = new ByteArrayOutputStream();
                try (ZipOutputStream zip = new ZipOutputStream(result)) {
                    appendFile(zip, dir.resolve(id + ".json"), 128 * 1024);
                    appendFile(zip, dir.resolve(id + ".zip"), MAX_ARCHIVE);
                }
                record(host, operator, "导出文件版本 " + id, true, null);
                return result.toByteArray();
            } catch (IOException e) { throw new BizException(409, "导出文件版本失败，请检查存储"); }
        }
    }

    private Version capture(Host host, String operator, Long sessionId, String source, String note, List<String> paths) {
        return capture(host, operator, sessionId, source, note, paths, null);
    }
    private Version capture(Host host, String operator, Long sessionId, String source, String note, List<String> paths, String retainedId) {
        if (paths == null || paths.isEmpty()) throw new BizException(400, "请先配置保护路径");
        String remote = remotePath();
        String password = password(host);
        String id = UUID.randomUUID().toString();
        Path archive = directory(host.getId()).resolve(id + ".zip");
        Path temp = directory(host.getId()).resolve(id + ".zip.tmp");
        Path pending = directory(host.getId()).resolve(id + ".audit-pending");
        boolean committed = false;
        try {
            repairAudits(host);
            helper(host, password, "prepare", remote, paths);
            var metadata = json.readTree(helper(host, password, "snapshot", remote, paths));
            if (!"BEFORE_RESTORE".equals(source) && metadata.path("files").asInt() == 0)
                throw new BizException(409, "保护范围内没有可备份的文件，请检查路径；自动保护尚未启用或本次变更未执行");
            if (("BASELINE".equals(source) || "AI".equals(source)) && !metadata.path("missing").isEmpty())
                throw new BizException(409, "保护路径不存在，请核对或先恢复文件：" + metadata.path("missing"));
            String fingerprint = metadata.path("fingerprint").asText();
            var existing = list(host.getId());
            // 不变的文件复用最近副本，避免每条 AI 命令重复占用空间。
            if ("AI".equals(source) && !existing.isEmpty() && fingerprint.equals(existing.getFirst().fingerprint())) {
                Version previous = existing.getFirst();
                if (!"OK".equals(status(host.getId(), previous))) throw new BizException(409, "最近的文件副本校验失败，请检查版本存储");
                if (sha(archiveBytes(directory(host.getId()).resolve(previous.id() + ".zip"))).equals(previous.archiveSha256())) {
                    record(host, operator, "复用文件版本 " + previous.id(), true, "AI 变更前 · 会话 " + sessionId);
                    return previous;
                }
                throw new BizException(409, "最近的文件副本校验失败，请检查版本存储");
            }
            long ordinary = existing.stream().filter(entry -> !"BEFORE_RESTORE".equals(entry.source())).count();
            if (!"BEFORE_RESTORE".equals(source) && ordinary >= MAX_VERSIONS - 1) throw new BizException(409, "已保留 49 个普通文件版本，请先清理；一个位置留给恢复前保护");
            long used = archiveUsage(host.getId());
            byte[] content = ssh.downloadFile(host, password, remote, MAX_ARCHIVE);
            if (content.length == 0) throw new BizException(409, "备份文件为空");
            long limit = "BEFORE_RESTORE".equals(source) ? MAX_STORAGE : MAX_STORAGE - 2L * MAX_ARCHIVE;
            long missingBytes = used + content.length - limit;
            if (missingBytes > 0) throw new BizException(409, "文件版本空间不足，还需释放至少 " + missingBytes + " 字节；请先核验并导出需要保留的副本");
            long diskMissing = content.length - Files.getFileStore(directory(host.getId())).getUsableSpace();
            if (diskMissing > 0) throw new BizException(409, "磁盘空间不足，还需至少 " + diskMissing + " 字节");
            Files.write(temp, content);
            privateFile(temp);
            if (!sha(content).equals(sha(archiveBytes(temp)))) throw new BizException(409, "备份写入后校验失败");
            validateSnapshot(temp, fingerprint, paths, metadata.path("files").asInt(), metadata.path("bytes").asLong());
            List<String> missing = new ArrayList<>();
            metadata.path("missing").forEach(item -> missing.add(item.asText()));
            Version version = new Version(id, host.getId(), Instant.now().toString(), operator, sessionId,
                source, note, List.copyOf(paths), metadata.path("files").asInt(), metadata.path("bytes").asLong(),
                missing, fingerprint, sha(content));
            writeJson(pending, version);
            Files.move(temp, archive, StandardCopyOption.ATOMIC_MOVE);
            writeJson(directory(host.getId()).resolve(id + ".json"), version);
            committed = true;
            record(host, operator, "创建文件版本 " + id, true, source + " · " + String.join("、", paths));
            Files.deleteIfExists(pending);
            if ("BEFORE_RESTORE".equals(source)) {
                for (Version old : existing) if ("BEFORE_RESTORE".equals(old.source()) && !old.id().equals(retainedId)) {
                    Files.deleteIfExists(directory(host.getId()).resolve(old.id() + ".json"));
                    Files.deleteIfExists(directory(host.getId()).resolve(old.id() + ".zip"));
                    Files.deleteIfExists(directory(host.getId()).resolve(old.id() + ".audit-pending"));
                }
            }
            return version;
        } catch (Exception e) {
            try {
                Files.deleteIfExists(temp);
                if (!committed) { Files.deleteIfExists(archive); Files.deleteIfExists(pending); }
            } catch (IOException ignored) { }
            try { record(host, operator, "创建文件版本", false, e.getMessage()); } catch (RuntimeException ignored) { }
            if (e instanceof BizException problem) throw problem;
            throw new BizException(409, (committed ? "文件副本已保存，但审计未确认；本次变更尚未执行：" : "文件备份失败，尚未执行变更：") + e.getMessage());
        } finally { cleanup(host, password, remote); }
    }

    private String helper(Host host, String password, String action, String archive, List<String> paths) {
        String args = Base64.getEncoder().encodeToString(json.writeValueAsBytes(Map.of("action", action, "archive", archive, "roots", paths)));
        String command = "python3 -c 'import base64;exec(base64.b64decode(\"" + helper + "\"))' '" + args + "'";
        var result = ssh.exec(host, password, command, 120);
        if (!Integer.valueOf(0).equals(result.exitCode())) throw new BizException(409,
            result.errorMessage() != null ? result.errorMessage() : result.stderr().isBlank() ? "主机备份助手执行失败" : result.stderr().strip());
        return result.stdout().strip();
    }
    private void cleanup(Host host, String password, String remote) {
        try { helper(host, password, "cleanup", remote, List.of()); } catch (RuntimeException ignored) { /* 原始副本已离机；临时目录可按前缀人工检查。 */ }
    }
    private Host require(Long hostId, String operator, boolean write) {
        if (hostId == null || hostId <= 0) throw new BizException(400, "请选择主机");
        Host host = hosts.require(hostId);
        hosts.assertCanUse(host, operator);
        if (!canWrite(host, operator)) {
            // 备份含完整文件内容。只读团队成员既不能恢复，也不应拿到副本记录。
            throw new BizException(403, "需要这台主机的运维权限才能管理文件版本");
        }
        return host;
    }
    private boolean canWrite(Host host, String operator) {
        var user = users.findByUsername(operator).orElse(null);
        return user != null && grants.canMakeChanges(user, host.getId());
    }
    private Object lock(Long id) { return locks[Math.floorMod(id.hashCode(), locks.length)]; }
    private String password(Host host) {
        String value = hosts.decryptPassword(host);
        if (value == null) throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
        return value;
    }
    private static String remotePath() { return "/var/tmp/zops-checkpoint-" + UUID.randomUUID() + "/files.zip"; }
    private Path directory(Long hostId) {
        Path dir = root.resolve(String.valueOf(hostId));
        try { Files.createDirectories(dir); privateDirectory(root); privateDirectory(dir); return dir; }
        catch (IOException e) { throw new BizException(500, "无法访问文件版本存储"); }
    }
    private Policy policy(Long hostId) {
        Path file = directory(hostId).resolve("policy.json");
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? readJson(file, Policy.class) : new Policy(false, List.of());
    }
    private List<Version> list(Long hostId) {
        try (var files = Files.list(directory(hostId))) {
            Set<String> ids = new HashSet<>();
            files.forEach(file -> {
                String name = file.getFileName().toString();
                if (name.matches("[a-f0-9-]{36}\\.(json|zip|zip\\.tmp)")) ids.add(name.substring(0, 36));
            });
            List<Version> result = new ArrayList<>();
            for (String id : ids) {
                try {
                    checkId(id);
                    Version value = readJson(directory(hostId).resolve(id + ".json"), Version.class);
                    if (!id.equals(value.id()) || !hostId.equals(value.hostId()) || value.createdAt() == null || value.paths() == null || value.missing() == null) throw new IllegalArgumentException();
                    result.add(value);
                } catch (RuntimeException e) {
                    result.add(new Version(id, hostId, Instant.EPOCH.toString(), "", null, "DAMAGED", "记录损坏或仅有归档", List.of(), 0, 0, List.of(), "", ""));
                }
            }
            return result.stream().sorted(Comparator.comparing(Version::createdAt).reversed()).toList();
        } catch (IOException e) { throw new BizException(500, "读取版本列表失败"); }
    }
    private Version version(Long hostId, String id) {
        checkId(id);
        Path file = directory(hostId).resolve(id + ".json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new BizException(404, "版本不存在");
        Version value = readJson(file, Version.class);
        if (!hostId.equals(value.hostId())) throw new BizException(403, "版本不属于这台主机");
        if (!id.equals(value.id()) || !"OK".equals(status(hostId, value))) throw new BizException(409, "版本记录或归档损坏，不能恢复");
        return value;
    }
    private static void checkId(String id) {
        try { if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException(); }
        catch (RuntimeException e) { throw new BizException(400, "版本编号不正确"); }
    }
    private Map<String, String> statuses(Long hostId, List<Version> versions) {
        Map<String, String> result = new HashMap<>();
        for (Version value : versions) result.put(value.id(), status(hostId, value));
        return result;
    }
    private String status(Long hostId, Version value) {
        Path dir = directory(hostId);
        if ("DAMAGED".equals(value.source())) return Files.exists(dir.resolve(value.id() + ".json")) ? "INVALID_RECORD" : "ORPHAN_ARCHIVE";
        Path archive = dir.resolve(value.id() + ".zip");
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) return "MISSING_ARCHIVE";
        try {
            if (!sha(archiveBytes(archive)).equals(value.archiveSha256())) return "DAMAGED_ARCHIVE";
        } catch (BizException e) { return "DAMAGED_ARCHIVE"; }
        return Files.exists(dir.resolve(value.id() + ".audit-pending")) ? "AUDIT_PENDING" : "OK";
    }
    private long archiveUsage(Long hostId) throws IOException {
        try (var files = Files.list(directory(hostId))) {
            long used = 0;
            for (Path file : files.filter(p -> p.getFileName().toString().matches("[a-f0-9-]{36}\\.zip(\\.tmp)?")).toList()) {
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) used = Math.addExact(used, Files.size(file));
            }
            return used;
        }
    }
    private void validateSnapshot(Path file, String fingerprint, List<String> paths, int expectedFiles, long expectedBytes) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            Set<String> names = new HashSet<>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!names.add(entry.getName())) throw new IOException("归档含重复条目");
            }
            var manifestEntry = zip.getEntry("manifest.json");
            if (manifestEntry == null || manifestEntry.getSize() < 0 || manifestEntry.getSize() > 4 * 1024 * 1024) throw new IOException("归档清单缺失或过大");
            byte[] raw;
            try (var input = zip.getInputStream(manifestEntry)) { raw = input.readNBytes(4 * 1024 * 1024 + 1); }
            if (raw.length > 4 * 1024 * 1024 || !sha(raw).equals(fingerprint)) throw new IOException("归档清单摘要不匹配");
            var manifest = json.readTree(raw);
            List<String> roots = new ArrayList<>();
            manifest.path("roots").forEach(value -> roots.add(value.asText()));
            if (!roots.equals(paths) || !manifest.path("entries").isArray() || manifest.path("entries").size() > 10000) throw new IOException("归档保护范围不匹配");
            int count = 0;
            long total = 0;
            Set<String> payloads = new HashSet<>();
            for (var item : manifest.path("entries")) {
                if (!"file".equals(item.path("type").asText())) continue;
                String key = item.path("key").asText();
                long size = item.path("size").asLong(-1);
                if (!key.matches("data/[0-9]+") || !payloads.add(key) || size < 0 || size > 64L * 1024 * 1024 || total + size > 64L * 1024 * 1024) throw new IOException("归档文件条目不合法");
                var entry = zip.getEntry(key);
                if (entry == null || entry.getSize() != size) throw new IOException("归档文件缺失或大小不匹配");
                byte[] bytes;
                try (var input = zip.getInputStream(entry)) { bytes = input.readNBytes((int) size + 1); }
                if (bytes.length != size || !sha(bytes).equals(item.path("sha256").asText())) throw new IOException("归档文件摘要不匹配");
                total += size;
                count++;
            }
            if (count != expectedFiles || total != expectedBytes || names.size() != payloads.size() + 1) throw new IOException("归档内容与快照统计不一致");
        }
    }
    private void repairAudits(Host host) throws IOException {
        Path dir = directory(host.getId());
        try (var files = Files.list(dir)) {
            for (Path marker : files.filter(p -> p.getFileName().toString().matches("[a-f0-9-]{36}\\.audit-pending")).toList()) {
                String id = marker.getFileName().toString().substring(0, 36);
                Path manifest = dir.resolve(id + ".json");
                if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) continue;
                Version value = readJson(manifest, Version.class);
                if (!id.equals(value.id()) || !host.getId().equals(value.hostId()) || !"AUDIT_PENDING".equals(status(host.getId(), value))) throw new BizException(409, "待补审计的文件副本损坏，请检查存储");
                if (!audit.hasFileVersionCreation(id)) record(host, value.operator(), "创建文件版本 " + id, true, value.source() + " · " + String.join("、", value.paths()));
                Files.delete(marker);
            }
        }
    }
    private <T> T readJson(Path path, Class<T> type) {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 128 * 1024) throw new IOException();
            return json.readValue(Files.readAllBytes(path), type);
        } catch (Exception e) { throw new BizException(500, "文件版本记录损坏，请检查平台持久化存储"); }
    }
    private static void appendFile(ZipOutputStream zip, Path file, int limit) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > limit) throw new IOException();
        zip.putNextEntry(new ZipEntry(file.getFileName().toString()));
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] chunk = new byte[32 * 1024];
            for (int n; (n = in.read(chunk)) != -1;) {
                if ((limit -= n) < 0) throw new IOException();
                zip.write(chunk, 0, n);
            }
        }
        zip.closeEntry();
    }

    private byte[] archiveBytes(Path path) {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_ARCHIVE) throw new IOException();
            return Files.readAllBytes(path);
        } catch (IOException e) { throw new BizException(409, "版本副本不存在、过大或无法读取"); }
    }
    private void writeJson(Path file, Object value) {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.write(temp, json.writeValueAsBytes(value)); privateFile(temp);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
            throw new BizException(500, "保存文件版本记录失败");
        }
    }
    private static void privateFile(Path file) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    }
    private static void privateDirectory(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
    }
    private static String sha(byte[] content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private void record(Host host, String operator, String action, boolean success, String note) {
        audit.recordForHost(host, operator, "[文件版本] " + action, SOURCE, success, note, success ? 0 : null, "", "", 0);
    }
    private static String safeNote(String note) {
        if (note == null || note.isBlank()) return "手动保存";
        if (note.length() > 120) throw new BizException(400, "版本备注最多 120 字");
        return note.strip();
    }
    public static String selectionIssue(String path) {
        try { validatePaths(List.of(path)); return null; }
        catch (BizException rejected) { return rejected.getMessage(); }
    }

    static List<String> validatePaths(List<String> input) {
        if (input == null || input.size() > 8) throw new BizException(400, "最多添加 8 个保护路径");
        List<String> result = new ArrayList<>();
        for (String raw : input) {
            if (raw == null || !raw.startsWith("/") || raw.length() > 512 || raw.chars().anyMatch(c -> c < 32) || List.of(raw.split("/")).contains("..")) throw new BizException(400, "保护路径必须是不含 .. 的绝对路径");
            String path = "/" + String.join("/", List.of(raw.split("/")).stream().filter(part -> !part.isEmpty() && !part.equals(".")).toList());
            if (List.of("/", "/etc", "/usr", "/usr/bin", "/usr/sbin", "/bin", "/sbin", "/lib", "/lib64", "/var", "/opt", "/srv", "/root", "/tmp", "/var/tmp").contains(path)
                || List.of("/proc", "/sys", "/dev", "/run", "/boot", "/var/lib", "/var/log", "/var/cache", "/etc/passwd", "/etc/shadow", "/etc/gshadow", "/etc/sudoers", "/etc/sudoers.d", "/etc/ssh", "/etc/pam.d", "/etc/cron.d", "/var/spool/cron", "/root/.ssh", "/home").stream().anyMatch(deny -> path.equals(deny) || path.startsWith(deny + "/"))) throw new BizException(400, "不能保护系统根目录、数据库目录或敏感路径：" + path);
            if (result.stream().anyMatch(p -> p.equals(path) || p.startsWith(path + "/") || path.startsWith(p + "/"))) throw new BizException(400, "保护路径不能重复或相互包含");
            result.add(path);
        }
        return List.copyOf(result);
    }
}
