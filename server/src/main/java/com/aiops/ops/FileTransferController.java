package com.aiops.ops;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.SshExecutor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件传输（SFTP）：轻堡垒机的「上传 / 下载审计」能力。
 *
 * <p>默认关闭。开启后仍然要求：主机必须是自己添加的、且持有覆盖该主机的部署授权。
 * 写入、读取和归档由远端安全助手处理，不跟随链接并拒绝受保护目录。
 *
 * <p>局限：这是文件级审计（谁、哪台机、哪个路径、多少字节），不是内容审计；
 * 真正的数据防泄漏还需要 DLP，不在本项目范围内。
 */
@RestController
@RequestMapping("/api/ops/files")
public class FileTransferController {

    private static final int MAX_BYTES = 8 * 1024 * 1024;

    /** 文本预览最多读多少字节：够看日志和配置，又不会把大文件拖进浏览器。 */
    private static final int PREVIEW_MAX_BYTES = 256 * 1024;

    /** 一次压缩最多打包多少项：路径多会让命令长度失控，也不好排查。 */
    private static final int MAX_ARCHIVE_SOURCES = 50;

    private final HostService hostService;
    private final SshExecutor ssh;
    private final RemoteFileAccess access;
    private final AuditQueryService audit;
    private final UserRepositories.UserRepo userRepo;
    private final DownloadCacheService downloads;
    private final RemoteFileMetaService meta;
    private final RemoteTrashService trash;
    private final RemoteFileMarkService marks;

    public FileTransferController(HostService hostService, SshExecutor ssh,
                                  RemoteFileAccess access, AuditQueryService audit,
                                  UserRepositories.UserRepo userRepo,
                                  DownloadCacheService downloads,
                                  RemoteFileMetaService meta,
                                  RemoteTrashService trash,
                                  RemoteFileMarkService marks) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.access = access;
        this.audit = audit;
        this.userRepo = userRepo;
        this.downloads = downloads;
        this.meta = meta;
        this.trash = trash;
        this.marks = marks;
    }

    /**
     * 目录总大小。列表里文件夹那一格默认显示「计算」，点了才真去 du ——
     * 列目录时为每个子目录都递归统计会让一次浏览变成几十秒。
     */
    @GetMapping("/size")
    public ApiResponse<Map<String, Object>> size(@RequestParam("hostId") Long hostId,
                                                 @RequestParam("path") String remotePath,
                                                 HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        RemoteFileMetaService.DirSize size = meta.dirSize(hostId, remotePath, user.getUsername());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", size.path());
        m.put("bytes", size.bytes());
        m.put("failed", size.truncated());
        m.put("message", size.message());
        return ApiResponse.ok(m);
    }

    /**
     * 批量解析属主名字。
     *
     * <p>列目录时只拿到 uid/gid 数字，名字要靠一次 getent 批量查。
     * 查不到就保留数字，不显示「未知」——对运维来说 1000 比未知更有用。
     */
    @GetMapping("/owners")
    public ApiResponse<Map<String, Object>> owners(@RequestParam("hostId") Long hostId,
                                                   @RequestParam(value = "uids", required = false) List<Integer> uids,
                                                   @RequestParam(value = "gids", required = false) List<Integer> gids,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        RemoteFileMetaService.IdNames names = meta.idNames(hostId, uids, gids, user.getUsername());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("users", names.users());
        m.put("groups", names.groups());
        return ApiResponse.ok(m);
    }

    @PostMapping("/upload")
    public ApiResponse<Map<String, Object>> upload(@RequestParam("hostId") Long hostId,
                                                   @RequestParam("remotePath") String remotePath,
                                                   @RequestParam("file") MultipartFile file,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "上传");
        String path = RemotePathPolicy.uploadTarget(remotePath);

        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请选择要上传的文件");
        }
        if (file.getSize() > 10L * 1024 * 1024 * 1024) {
            throw new BizException(400, "文件超过 10GB 上限");
        }

        String operator = user.getUsername();
        String command = "[文件上传] -> " + path + "（" + file.getSize() + " 字节）";
        try {
            String password = hostService.decryptPassword(host);
            if (password == null) {
                throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
            }
            try (var input = file.getInputStream()) {
                ssh.uploadFile(host, password, path, input, file.getSize());
            }
            audit.recordForHost(host, operator, command, CommandAudit.SOURCE_MANUAL,
                true, null, 0, "", "", 0);
            return ApiResponse.ok(Map.of(
                "path", path,
                "bytes", file.getSize()));
        } catch (IOException e) {
            throw new BizException(400, "读取上传文件失败：" + e.getMessage());
        } catch (RuntimeException e) {
            audit.recordForHost(host, operator, command, CommandAudit.SOURCE_MANUAL,
                false, e.getMessage(), null, null, null, 0);
            throw e;
        }
    }

    /** 列目录：文件管理页用它浏览远端目录。 */
    @GetMapping("/list")
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam("hostId") Long hostId,
                                                      @RequestParam(value = "path", required = false) String remotePath,
                                                      HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        String path = RemotePathPolicy.listPath(
            remotePath == null || remotePath.isBlank() ? "/" : remotePath);

        try {
            String password = hostService.decryptPassword(host);
            if (password == null) {
                throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
            }
            List<Map<String, Object>> entries = ssh.listFiles(host, password, path);
            // 标记受保护路径：前端据此把「进去也不能上传/下载」的目录画成灰色，
            // 不用让用户点进去撞一次错误才知道。
            String base = "/".equals(path) ? "/" : path.replaceAll("/+$", "") + "/";
            boolean backup = "true".equals(http.getParameter("forBackup"));
            for (Map<String, Object> e : entries) {
                String child = base + e.get("name");
                boolean restricted = RemotePathPolicy.isRestricted(child);
                e.put("restricted", restricted);
                if (backup) {
                    String issue = com.aiops.version.FileVersionService.selectionIssue(child);
                    if (issue != null) e.put("backupIssue", issue);
                }
                // SFTP 的 ls 给的是 rwxr-xr-x 十位串；列表里显示 0755 更好认，
                // 也方便「复制给同事照着改权限」。
                e.put("mode", RemoteFileMetaService.octalFromPerms(asText(e.get("perms"))));
            }
            enrichOwners(host, user.getUsername(), entries);
            audit.recordForHost(host, user.getUsername(), "[文件浏览] " + path,
                CommandAudit.SOURCE_MANUAL, true, null, 0, "", "", 0);
            return ApiResponse.ok(entries);
        } catch (RuntimeException e) {
            audit.recordForHost(host, user.getUsername(), "[文件浏览] " + path,
                CommandAudit.SOURCE_MANUAL, false, e.getMessage(), null, null, null, 0);
            throw e;
        }
    }

    /**
     * 压缩：把若干远端路径打成一个包。
     *
     * <p>压缩在远端执行 tar/zip —— 走的是命令执行通道，因此同样要过部署授权与审计。
     * 路径参数不拼进 shell 字符串：每个路径单独做单引号包裹并转义内部的单引号，
     * 避免命令注入（文件名里带 {@code ;} 或反引号就能拼出第二条命令）。
     */
    @PostMapping("/compress")
    public ApiResponse<Map<String, Object>> compress(@RequestParam("hostId") Long hostId,
                                                     @RequestParam("format") String format,
                                                     @RequestParam("output") String outputPath,
                                                     @RequestParam("sources") List<String> sources,
                                                     HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "compress", "压缩");
        if (sources == null || sources.isEmpty()) {
            throw new BizException(400, "请至少选择一个要压缩的文件或目录");
        }
        if (sources.size() > MAX_ARCHIVE_SOURCES) {
            throw new BizException(400, "一次最多压缩 " + MAX_ARCHIVE_SOURCES + " 项");
        }
        String out = RemotePathPolicy.compressOutput(outputPath);
        if (!"zip".equalsIgnoreCase(format) && !"tar.gz".equalsIgnoreCase(format)) {
            throw new BizException(400, "只支持 zip 和 tar.gz 格式");
        }
        String fmt = "zip".equalsIgnoreCase(format) ? "zip" : "tar.gz";
        if ("zip".equals(fmt)) {
            // zip 的包名必须以 .zip 结尾，否则远端 zip 会拒绝
            if (!out.toLowerCase().endsWith(".zip")) {
                out = out + ".zip";
            }
        } else if (!out.endsWith(".tar.gz") && !out.endsWith(".tgz")) {
            out = out + ".tar.gz";
        }

        List<String> checked = new ArrayList<>();
        for (String s : sources) {
            String p = RemotePathPolicy.compressSource(s);
            for (String existing : checked) {
                if (p.equals(existing) || p.startsWith(existing + "/") || existing.startsWith(p + "/")) {
                    throw new BizException(400, "压缩源不能重复或互相包含");
                }
            }
            checked.add(p);
        }
        List<String> args = new ArrayList<>();
        args.add(fmt);
        args.add(out);
        args.addAll(checked);
        String cmd = SshExecutor.secureFileCommand("compress", args);

        return runArchiveCommand(host, user, cmd, "[文件压缩] -> " + out, Map.of(
            "path", out, "format", fmt));
    }

    /**
     * 解压：把压缩包解到指定目录。
     *
     * <p>目标目录同样受写路径黑名单保护 —— 解压到 {@code /etc} 等价于覆盖系统文件。
     * 解压命令固定形态（不允许用户传入任意参数），路径一律单引号包裹。
     */
    @PostMapping("/extract")
    public ApiResponse<Map<String, Object>> extract(@RequestParam("hostId") Long hostId,
                                                     @RequestParam("archive") String archivePath,
                                                     @RequestParam("target") String targetDir,
                                                     HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "extract", "解压");
        String archive = RemotePathPolicy.extractArchive(archivePath);
        String target = RemotePathPolicy.extractTarget(targetDir);

        String lower = archive.toLowerCase();
        if (!lower.endsWith(".zip") && !lower.endsWith(".tar.gz")
                && !lower.endsWith(".tgz") && !lower.endsWith(".tar")) {
            throw new BizException(400, "只支持 .zip / .tar / .tar.gz / .tgz 格式");
        }
        String cmd = SshExecutor.secureFileCommand("extract", List.of(archive, target));

        return runArchiveCommand(host, user, cmd, "[文件解压] " + archive + " -> " + target,
            Map.of("target", target));
    }

    /**
     * 新建目录。
     *
     * <p>路径按「写入」规则校验（系统目录、引导目录仍然拒绝），
     * 名称只允许常规字符，避免拼出 -rf 之类的东西。
     */
    @PostMapping("/mkdir")
    public ApiResponse<Map<String, Object>> mkdir(@RequestParam("hostId") Long hostId,
                                                  @RequestParam("path") String path,
                                                  HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "写入");
        String target = RemotePathPolicy.uploadTarget(path);
        return runArchiveCommand(host, user, SshExecutor.secureFileCommand("mkdir", List.of(target)),
            "[新建目录] " + target, Map.of("path", target));
    }

    /** 重命名 / 移动。源和目标都按写入规则校验。 */
    @PostMapping("/rename")
    public ApiResponse<Map<String, Object>> rename(@RequestParam("hostId") Long hostId,
                                                   @RequestParam("from") String from,
                                                   @RequestParam("to") String to,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "写入");
        String src = RemotePathPolicy.mutableSource(from);
        String dst = RemotePathPolicy.uploadTarget(to);
        if (src.equals(dst)) {
            throw new BizException(400, "新名字和原名字一样");
        }
        return runArchiveCommand(host, user, SshExecutor.secureFileCommand("move", List.of(src, dst, "false")),
            "[重命名] " + src + " -> " + dst, Map.of("path", dst));
    }

    /**
     * 删除文件或目录（递归）。
     *
     * <p>默认进回收站（移动到主机上的隔离目录），可用 {@code permanent=true}
     * 直接 {@code rm -rf} —— 界面上那个「永久删除」勾选项走的就是这条路。
     * 确认步骤在前端，这里只做路径与权限校验。
     */
    @DeleteMapping
    public ApiResponse<Map<String, Object>> delete(@RequestParam("hostId") Long hostId,
                                                   @RequestParam("path") String path,
                                                   @RequestParam(value = "permanent", defaultValue = "false")
                                                   boolean permanent,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "写入");
        String target = RemotePathPolicy.mutableSource(path);
        if ("/".equals(target)) {
            throw new BizException(400, "不能删除根目录");
        }
        if (!permanent) {
            String token = trash.moveToTrash(hostId, target, user.getUsername());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", target);
            m.put("trashed", true);
            m.put("token", token);
            return ApiResponse.ok(m);
        }
        return runArchiveCommand(host, user, SshExecutor.secureFileCommand("remove", List.of(target)),
            "[永久删除] " + target, Map.of("path", target, "trashed", false));
    }

    /** 回收站列表。 */
    @GetMapping("/trash")
    public ApiResponse<List<Map<String, Object>>> trashList(@RequestParam("hostId") Long hostId,
                                                            HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (RemoteTrashService.TrashItem it : trash.list(hostId, user.getUsername())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("token", it.token());
            m.put("name", it.name());
            m.put("origin", it.origin());
            m.put("size", it.size());
            m.put("deletedAt", it.deletedAt());
            m.put("mode", it.mode());
            rows.add(m);
        }
        return ApiResponse.ok(rows);
    }

    /** 从回收站还原。 */
    @PostMapping("/trash/restore")
    public ApiResponse<Map<String, Object>> trashRestore(@RequestParam("hostId") Long hostId,
                                                         @RequestParam("token") String token,
                                                         HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "写入");
        String origin = trash.restore(hostId, token, user.getUsername());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("restored", origin);
        return ApiResponse.ok(m);
    }

    /** 彻底删除：给 token 只清一条，不给就清空整个回收站。 */
    @PostMapping("/trash/purge")
    public ApiResponse<Map<String, Object>> trashPurge(@RequestParam("hostId") Long hostId,
                                                       @RequestParam(value = "token", required = false) String token,
                                                       HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "写入");
        trash.purge(hostId, token, user.getUsername());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("purged", token == null || token.isBlank() ? "all" : token);
        return ApiResponse.ok(m);
    }

    /**
     * 备注表：路径 → 备注。按主机共享，别人写的备注这里也能看到。
     */
    @GetMapping("/remarks")
    public ApiResponse<Map<String, String>> remarks(@RequestParam("hostId") Long hostId,
                                                    HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        return ApiResponse.ok(marks.remarks(hostId));
    }

    /** 写备注；传空备注即删除。备注不碰目标机，只是平台侧的标签。 */
    @PostMapping("/remarks")
    public ApiResponse<Map<String, Object>> saveRemark(@RequestParam("hostId") Long hostId,
                                                       @RequestParam("path") String path,
                                                       @RequestParam(value = "remark", required = false)
                                                       String remark,
                                                       HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        String saved = marks.saveRemark(hostId, path, remark, user.getUsername());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", saved);
        m.put("remark", remark == null ? "" : remark.trim());
        return ApiResponse.ok(m);
    }

    /** 收藏夹：只返回当前账号自己的收藏。 */
    @GetMapping("/favorites")
    public ApiResponse<List<Map<String, Object>>> favorites(@RequestParam("hostId") Long hostId,
                                                            HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (FileFavorite f : marks.favorites(user.getUsername(), hostId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", f.getId());
            m.put("path", f.getPath());
            m.put("name", f.getName());
            m.put("createdAt", f.getCreatedAt() == null ? null : f.getCreatedAt().toString());
            rows.add(m);
        }
        return ApiResponse.ok(rows);
    }

    /** 收藏一个路径；重复收藏同一路径返回已有记录。 */
    @PostMapping("/favorites")
    public ApiResponse<Map<String, Object>> addFavorite(@RequestParam("hostId") Long hostId,
                                                        @RequestParam("path") String path,
                                                        @RequestParam(value = "name", required = false)
                                                        String name,
                                                        HttpServletRequest http) {
        SysUser user = requireUser(http);
        access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        FileFavorite f = marks.addFavorite(user.getUsername(), hostId, path, name);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.getId());
        m.put("path", f.getPath());
        m.put("name", f.getName());
        return ApiResponse.ok(m);
    }

    /** 取消收藏；只能删自己的，别人的 id 一律按不存在处理。 */
    @DeleteMapping("/favorites/{id}")
    public ApiResponse<Map<String, Object>> removeFavorite(@PathVariable("id") Long id,
                                                           HttpServletRequest http) {
        SysUser user = requireUser(http);
        // 没有 hostId 可查，但账号级开关与文件权限仍然要过 —— 关掉文件能力后
        // 也不该还能改收藏。
        access.requireEnabled(user);
        access.requireFilePerm(user, "list", "浏览目录");
        marks.removeFavorite(id, user.getUsername());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("deleted", true);
        return ApiResponse.ok(m);
    }

    /**
     * 移动 / 复制。
     *
     * <p>和「重命名」分开：重命名是同目录改名，这里是跨目录搬运。
     * 源按读规则、目标按写规则各校验一次，任意一端落在受保护目录都会拒绝。
     * {@code overwrite=false} 时用 {@code -n}，不覆盖同名文件 —— 覆盖不可撤销，
     * 必须由用户显式勾选才做。
     */
    @PostMapping("/move")
    public ApiResponse<Map<String, Object>> move(@RequestParam("hostId") Long hostId,
                                                 @RequestParam("from") String from,
                                                 @RequestParam("to") String to,
                                                 @RequestParam(value = "copy", defaultValue = "false") boolean copy,
                                                 @RequestParam(value = "overwrite", defaultValue = "false") boolean overwrite,
                                                 HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "upload", "写入");
        String src = copy ? RemotePathPolicy.downloadSource(from) : RemotePathPolicy.mutableSource(from);
        String dst = RemotePathPolicy.uploadTarget(to);
        if (src.equals(dst)) {
            throw new BizException(400, "源和目标路径相同");
        }
        // 把目录搬进自己内部会把树搬坏（cp -a /a /a/b 会无限递归）
        if (dst.startsWith(src + "/")) {
            throw new BizException(400, "不能把目录移动到它自己的子目录里");
        }
        String cmd = SshExecutor.secureFileCommand(copy ? "copy" : "move",
            List.of(src, dst, Boolean.toString(overwrite)));
        String label = copy ? "[复制] " : "[移动] ";
        return runArchiveCommand(host, user, cmd, label + src + " -> " + dst,
            Map.of("path", dst, "copy", copy, "overwritten", String.valueOf(overwrite)));
    }

    /**
     * 读一段文本文件预览。
     *
     * <p>只做只读查看：走 SFTP 读取、限制字节数、拒绝二进制。
     * 受保护目录（私钥、shadow、数据库数据目录）仍然按读规则拒绝。
     */
    @GetMapping("/preview")
    public ApiResponse<Map<String, Object>> preview(@RequestParam("hostId") Long hostId,
                                                    @RequestParam("path") String path,
                                                    HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "list", "浏览目录");
        String target = RemotePathPolicy.downloadSource(path);

        String password = hostService.decryptPassword(host);
        if (password == null) {
            throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
        }
        byte[] bytes;
        try {
            bytes = ssh.downloadFile(host, password, target, PREVIEW_MAX_BYTES);
        } catch (RuntimeException e) {
            throw new BizException(400, "读取文件失败：" + e.getMessage());
        }
        // 二进制文件不预览：直接告诉用户去下载，别把乱码丢进页面
        if (looksBinary(bytes)) {
            return ApiResponse.ok(Map.of("path", target, "binary", true,
                "bytes", bytes.length, "text", ""));
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        boolean truncated = bytes.length >= PREVIEW_MAX_BYTES;
        audit.recordForHost(host, user.getUsername(), "[文件预览] " + target,
            CommandAudit.SOURCE_MANUAL, true, null, 0, "", "", 0);
        return ApiResponse.ok(Map.of(
            "path", target,
            "binary", false,
            "bytes", bytes.length,
            "truncated", truncated,
            "text", text));
    }

    /** 前 8KB 里出现 NUL 就当成二进制；UTF-8 文本不会有 NUL。 */
    private static boolean looksBinary(byte[] bytes) {
        int n = Math.min(bytes.length, 8192);
        for (int i = 0; i < n; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /** POSIX 单引号转义：路径里的引号不会跑出字符串。 */


    /** 压缩/解压共用：执行命令、判结果、记审计。 */
    private ApiResponse<Map<String, Object>> runArchiveCommand(Host host, SysUser user,
                                                               String cmd, String auditText,
                                                               Map<String, Object> extra) {
        try {
            String password = hostService.decryptPassword(host);
            if (password == null) {
                throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
            }
            com.aiops.ssh.SshExecutor.SshExecResult r = ssh.exec(host, password, cmd, 300);
            if (!r.isSuccess()) {
                String why = r.errorMessage() != null && !r.errorMessage().isBlank()
                    ? r.errorMessage()
                    : (r.stderr() == null || r.stderr().isBlank()
                        ? "退出码 " + r.exitCode() : r.stderr().trim());
                audit.recordForHost(host, user.getUsername(), auditText,
                    CommandAudit.SOURCE_MANUAL, false, why, null, null, null, 0);
                throw new BizException(400, "执行失败：" + why);
            }
            audit.recordForHost(host, user.getUsername(), auditText,
                CommandAudit.SOURCE_MANUAL, true, null, 0, "", "", 0);
            Map<String, Object> out = new LinkedHashMap<>(extra);
            out.put("output", r.stdout() == null ? "" : r.stdout().trim());
            return ApiResponse.ok(out);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            audit.recordForHost(host, user.getUsername(), auditText,
                CommandAudit.SOURCE_MANUAL, false, e.getMessage(), null, null, null, 0);
            throw e;
        }
    }

    /**
     * 单引号包裹一个参数，并转义内部的单引号。
     *
     * <p>shell 里 {@code '} 里的内容不做任何展开，把 {@code '} 写成 {@code '\''}
     * 就能安全地把任意字符（含空格、{@code ;}、反引号）原样传成一个参数。
     */
    static String shellQuote(String arg) {
        return "'" + arg.replace("'", "'\\''") + "'";
    }

    @GetMapping("/download")
    public ResponseEntity<byte[]> download(@RequestParam("hostId") Long hostId,
                                           @RequestParam("path") String remotePath,
                                           HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "download", "下载");
        String path = RemotePathPolicy.downloadSource(remotePath);
        String operator = user.getUsername();
        String command = "[文件下载] <- " + path;

        byte[] body;
        try {
            String password = hostService.decryptPassword(host);
            if (password == null) {
                throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
            }
            body = ssh.downloadFile(host, password, path, MAX_BYTES);
            audit.recordForHost(host, operator, command + "（" + body.length + " 字节）",
                CommandAudit.SOURCE_MANUAL, true, null, 0, "", "", 0);
        } catch (RuntimeException e) {
            audit.recordForHost(host, operator, command, CommandAudit.SOURCE_MANUAL,
                false, e.getMessage(), null, null, null, 0);
            throw e;
        }

        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.isBlank()) {
            name = "download.bin";
        }
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename*=UTF-8''" + encoded)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .body(body);
    }

    /**
     * 大文件下载准备：先把远端文件拉到应用服务器缓存，返回 downloadId。
     * 真正的下载走 {@link #downloadCached} 的 Range 接口，浏览器可以并发分段拉取。
     */
    @PostMapping("/download/prepare")
    public ApiResponse<Map<String, Object>> prepareDownload(@RequestParam("hostId") Long hostId,
                                                            @RequestParam("path") String remotePath,
                                                            HttpServletRequest http) {
        SysUser user = requireUser(http);
        Host host = access.requireUsableHost(user, hostId);
        access.requireFilePerm(user, "download", "下载");
        String path = RemotePathPolicy.downloadSource(remotePath);
        String password = hostService.decryptPassword(host);
        if (password == null) {
            throw new BizException(400, HostService.CREDENTIAL_BROKEN_HINT);
        }
        DownloadCacheService.Entry e = downloads.prepare(user.getId(), host, password, path);
        audit.recordForHost(host, user.getUsername(), "[文件下载准备] <- " + path,
            CommandAudit.SOURCE_MANUAL, true, null, 0, "", "", 0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("downloadId", e.downloadId);
        m.put("status", e.status);
        m.put("size", e.size);
        return ApiResponse.ok(m);
    }

    @GetMapping("/download/{downloadId}/status")
    public ApiResponse<Map<String, Object>> downloadStatus(@PathVariable String downloadId,
                                                           HttpServletRequest http) {
        SysUser user = requireUser(http);
        requireCachedDownloadAccess(user, downloadId);
        DownloadCacheService.Entry e = downloads.status(user.getId(), downloadId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", e.status);
        m.put("size", e.size);
        m.put("error", e.error);
        return ApiResponse.ok(m);
    }

    /** 返回 Resource，由 MVC 按 Range 自动输出分片和 416，供浏览器并发下载。 */
    @GetMapping("/download/{downloadId}")
    public ResponseEntity<org.springframework.core.io.Resource> downloadCached(@PathVariable String downloadId,
                                            HttpServletRequest http) throws IOException {
        SysUser user = requireUser(http);
        requireCachedDownloadAccess(user, downloadId);
        Path file = downloads.file(user.getId(), downloadId);
        var resource = new org.springframework.core.io.FileSystemResource(file);
        return ResponseEntity.ok()
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .body(resource);
    }

    private void requireCachedDownloadAccess(SysUser user, String downloadId) {
        var entry = downloads.requireOwned(user.getId(), downloadId);
        access.requireUsableHost(user, entry.hostId);
        access.requireFilePerm(user, "download", "下载");
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    /**
     * 把 uid/gid 数字换成用户名与组名。
     *
     * <p>失败时静默保留数字：属主名字是锦上添花，不该因为它查不到就让整个列目录报错。
     */
    private void enrichOwners(Host host, String operator, List<Map<String, Object>> entries) {
        List<Integer> uids = new ArrayList<>();
        List<Integer> gids = new ArrayList<>();
        for (Map<String, Object> e : entries) {
            uids.add(asInt(e.get("uid")));
            gids.add(asInt(e.get("gid")));
        }
        if (uids.isEmpty() && gids.isEmpty()) {
            return;
        }
        try {
            RemoteFileMetaService.IdNames names = meta.idNames(host.getId(), uids, gids, operator);
            for (Map<String, Object> e : entries) {
                String userName = names.users().get(String.valueOf(asInt(e.get("uid"))));
                String groupName = names.groups().get(String.valueOf(asInt(e.get("gid"))));
                e.put("user", userName == null ? "" : userName);
                e.put("group", groupName == null ? "" : groupName);
            }
        } catch (RuntimeException ex) {
            // getent 不可用（极简镜像没有）时保持空字符串，前端回退显示数字
            for (Map<String, Object> e : entries) {
                e.put("user", "");
                e.put("group", "");
            }
        }
    }

    private static int asInt(Object v) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? -1 : Integer.parseInt(v.toString());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String asText(Object v) {
        return v == null ? "" : v.toString();
    }
}
