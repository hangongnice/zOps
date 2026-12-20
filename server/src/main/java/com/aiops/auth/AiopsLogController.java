package com.aiops.auth;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 平台自身的运行日志（「面板日志 → 系统日志」页签）。
 *
 * <p>只读本地日志目录，不碰目标主机，因此不需要部署授权，只有管理员能看 ——
 * 日志里会带路径、用户名、异常栈，对普通用户没有意义。
 *
 * <p>安全边界：文件名由服务端在白名单里比对（只接受日志目录下按我们规则命名的
 * {@code aiops*.log*}），绝不把请求参数拼进路径，也不允许 {@code ..}。
 */
@RestController
@RequestMapping("/api/admin/logs")
public class AiopsLogController {
    /**
     * 有效平台日志权限：团队版仅限平台管理员；个人版开放给具备面板共享设置权限的管理账号。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    private boolean canReadSystemLogs(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.canManagePanelSettings(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    /** 与 application.yaml 的 logging.file.name 同源，改一处即可。 */
    private final Path logDir;
    private final UserRepositories.UserRepo userRepo;

    /** 单次最多返回多少行：日志页是「看最近发生了什么」，不是全量导出。 */
    private static final int MAX_LINES = 1000;
    private static final int DEFAULT_LINES = 200;

    /**
     * 与 logging.pattern.file 对应：
     * {@code 2026-11-13 19:00:00.123 INFO  [http-nio-48080-exec-1] c.a.SomeClass - 正文}
     */
    private static final Pattern LINE = Pattern.compile(
        "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\w+)\\s+\\[([^]]*)]\\s+(\\S+)\\s+-\\s?(.*)$");

    public AiopsLogController(@Value("${logging.file.name:logs/aiops.log}") String logFile,
                              UserRepositories.UserRepo userRepo) {
        this.logDir = Paths.get(logFile).toAbsolutePath().getParent();
        this.userRepo = userRepo;
    }

    /** 可选日志文件清单：主文件 + 已切分的归档，按名字倒序（最新的在前）。 */
    @GetMapping("/files")
    public ApiResponse<List<Map<String, Object>>> files(HttpServletRequest req) {
        requireAdmin(req);
        List<Map<String, Object>> out = new ArrayList<>();
        if (!Files.isDirectory(logDir)) {
            return ApiResponse.ok(out);
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(logDir, "aiops*.log*")) {
            List<Path> files = new ArrayList<>();
            stream.forEach(files::add);
            files.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
            for (Path f : files) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", f.getFileName().toString());
                try {
                    m.put("size", Files.size(f));
                    m.put("modifiedAt", Files.getLastModifiedTime(f).toInstant().toString());
                } catch (IOException e) {
                    m.put("size", 0);
                    m.put("modifiedAt", "");
                }
                out.add(m);
            }
        } catch (IOException e) {
            throw new BizException(500, "读取日志目录失败：" + e.getMessage());
        }
        return ApiResponse.ok(out);
    }

    /**
     * 读日志。
     *
     * @param file     文件名（可省略，默认主文件 aiops.log）
     * @param keyword  正文包含匹配（不区分大小写）
     * @param level    只保留某个级别（ERROR / WARN / INFO …）
     * @param limit    返回多少行，默认 200，最多 1000
     * @param order    tail（默认，最新在后）/ head（最早在前）
     */
    @GetMapping
    public ApiResponse<Map<String, Object>> read(@RequestParam(required = false) String file,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String level,
                                                 @RequestParam(required = false) String from,
                                                 @RequestParam(required = false) String to,
                                                 @RequestParam(defaultValue = "200") int limit,
                                                 @RequestParam(defaultValue = "tail") String order,
                                                 HttpServletRequest req) {
        requireAdmin(req);
        Path target = resolve(file);
        int n = Math.min(Math.max(limit, 1), MAX_LINES);

        List<String> raw;
        try {
            if (target.getFileName().toString().endsWith(".gz")) {
                try (var input = new java.util.zip.GZIPInputStream(Files.newInputStream(target));
                     var reader = new java.io.BufferedReader(new java.io.InputStreamReader(input, StandardCharsets.UTF_8))) {
                    raw = reader.lines().toList();
                }
            } else raw = Files.readAllLines(target, StandardCharsets.UTF_8);
        } catch (IOException | java.io.UncheckedIOException e) {
            throw new BizException(500, "读取日志文件失败：" + e.getMessage());
        }

        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase(Locale.ROOT);
        String lv = level == null || level.isBlank() ? null : level.trim().toUpperCase(Locale.ROOT);
        Instant fromAt = parseInstant(from);
        Instant toAt = parseInstant(to);

        List<Map<String, Object>> rows = new ArrayList<>();
        // 多行异常栈：不以时间戳开头的行归属上一条
        Map<String, Object> current = null;
        for (String line : raw) {
            Matcher m = LINE.matcher(line);
            if (m.matches()) {
                current = new LinkedHashMap<>();
                current.put("time", m.group(1));
                current.put("level", m.group(2).trim().toUpperCase(Locale.ROOT));
                current.put("thread", m.group(3));
                current.put("logger", m.group(4));
                current.put("message", m.group(5));
                current.put("raw", line);
                rows.add(current);
            } else if (current != null) {
                // 栈帧/续行：拼回上一条，不单独成行
                current.put("message", current.get("message") + "\n" + line);
                current.put("raw", current.get("raw") + "\n" + line);
            }
            // 第一条之前的残行（比如上一次切分剩下的半截）直接丢掉
        }

        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (lv != null && !lv.equals(r.get("level"))) {
                continue;
            }
            if (kw != null) {
                String all = (r.get("message") + " " + r.get("logger")).toLowerCase(Locale.ROOT);
                if (!all.contains(kw)) {
                    continue;
                }
            }
            if (fromAt != null || toAt != null) {
                Instant at = parseLineTime(String.valueOf(r.get("time")));
                if (at != null) {
                    if (fromAt != null && at.isBefore(fromAt)) {
                        continue;
                    }
                    if (toAt != null && at.isAfter(toAt)) {
                        continue;
                    }
                }
            }
            filtered.add(r);
        }

        int total = filtered.size();
        List<Map<String, Object>> page;
        if ("head".equalsIgnoreCase(order)) {
            page = filtered.subList(0, Math.min(n, total));
        } else {
            page = filtered.subList(Math.max(0, total - n), total);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("file", target.getFileName().toString());
        out.put("total", total);
        out.put("returned", page.size());
        out.put("items", new ArrayList<>(page));
        return ApiResponse.ok(out);
    }

    /**
     * 文件名白名单：只接受日志目录下、按我们规则命名的文件。
     *
     * <p>这是这个控制器唯一接受外部输入的地方，所以校验写成「解析后必须仍在同一目录、
     * 且文件名匹配固定模式」，而不是「拒绝 ..」这种黑名单。
     */
    private Path resolve(String file) {
        String name = file == null || file.isBlank() ? "aiops.log" : file.trim();
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new BizException(400, "文件名不合法");
        }
        if (!name.matches("^aiops[\\w.-]*\\.log(\\.gz)?$")) {
            throw new BizException(400, "只能读取平台自身的日志文件");
        }
        Path p = logDir.resolve(name).normalize();
        if (!p.getParent().equals(logDir)) {
            throw new BizException(400, "文件名不合法");
        }
        if (!Files.isRegularFile(p)) {
            throw new BizException(404, "日志文件不存在：" + name);
        }
        return p;
    }

    private SysUser requireAdmin(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        if (!canReadSystemLogs(u)) {
            throw new BizException(403, "只有面板管理员可查看平台运行日志");
        }
        return u;
    }

    private static Instant parseInstant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(s.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final DateTimeFormatter LINE_TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private static Instant parseLineTime(String s) {
        try {
            return java.time.LocalDateTime.parse(s, LINE_TIME).atZone(ZoneId.systemDefault()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
