package com.aiops.config;

import com.aiops.common.ApiResponse;
import com.aiops.common.WorkspacePage;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Web 支撑入口：健康检查、前端页面回退，以及文件上传下载（目前用于系统 logo）。
 *
 * <p>健康检查与 SPA 回退原来各占一个 Controller；它们都只是「让网页能打开」的管道，
 * 合进这里后，config 包少一个只做转发的薄类。
 */
@RestController
public class WebSupportController {

    private static final Logger log = LoggerFactory.getLogger(WebSupportController.class);

    private final FileStorageService storage;
    private final SystemConfigService config;
    private final UserRepositories.UserRepo userRepo;
    private final JdbcTemplate jdbcTemplate;
    private final SingleInstanceGuard instanceGuard;
    private final ApplicationAvailability availability;

    /** 本机面板设置（品牌/logo）的有效身份判定。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    public WebSupportController(FileStorageService storage, SystemConfigService config,
                                UserRepositories.UserRepo userRepo, JdbcTemplate jdbcTemplate,
                                SingleInstanceGuard instanceGuard,
                                ApplicationAvailability availability) {
        this.storage = storage;
        this.config = config;
        this.userRepo = userRepo;
        this.jdbcTemplate = jdbcTemplate;
        this.instanceGuard = instanceGuard;
        this.availability = availability;
    }

    // ==================== 健康检查与前端回退 ====================

    /**
     * 存活探针：只回答「进程还在吗」。
     *
     * <p>不要在这里探数据库 —— 数据库挂了时进程本身是活的，把流量继续导给它没有意义。
     * 需要判断「能不能接流量」请用 {@code /api/ready}。
     */
    @GetMapping("/api/ping")
    public Map<String, Object> ping() {
        return Map.of(
            "status", "ok",
            "app", "aiops",
            "ts", System.currentTimeMillis()
        );
    }

    /**
     * 就绪探针：先确认应用已进入可接流量状态，再查一次数据库。
     *
     * <p>结构检查在组件初始化时完成；Web 端口监听后，其他 {@code ApplicationReadyEvent}
     * 的监听器仍可能没跑完。Spring Boot 只有在这些监听器
     * 全部成功后才会发布 {@code ACCEPTING_TRAFFIC}；在此之前必须回 503，
     * 否则缺表的新实例会在启动失败退出前短暂被负载均衡当成健康实例。
     *
     * <p>数据库连不上同样回 503，让反向代理与负载均衡把流量摘走。
     * 以前只有 {@code /api/ping}（静态返回 200），数据库挂了照样 200，
     * 流量会一直打到坏实例上。
     */
    @GetMapping("/api/ready")
    public ResponseEntity<Map<String, Object>> ready() {
        // 未开始接流量或正在停止时，即使 select 1 成功也不能对外声明就绪。
        if (availability.getReadinessState() != ReadinessState.ACCEPTING_TRAFFIC) {
            return ResponseEntity.status(503).body(Map.of(
                "status", "not-ready",
                "app", "aiops",
                "reason", "应用尚未就绪",
                "ts", System.currentTimeMillis()
            ));
        }
        // 协调设施不可用时，即使数据库能 select 1，也需要摘流。
        if (!instanceGuard.isAvailable()) {
            return ResponseEntity.status(503).body(Map.of(
                "status", "not-ready",
                "app", "aiops",
                "reason", instanceGuard.isMultiInstance() ? "集群协调不可用" : "单实例锁已丢失",
                "detail", String.valueOf(instanceGuard.unavailableReason()),
                "ts", System.currentTimeMillis()
            ));
        }
        try {
            jdbcTemplate.queryForObject("select 1", Integer.class);
            return ResponseEntity.ok(Map.of(
                "status", "ready",
                "app", "aiops",
                "ts", System.currentTimeMillis()
            ));
        } catch (RuntimeException e) {
            log.warn("就绪检查失败（数据库不可用）：{}", e.getMessage());
            return ResponseEntity.status(503).body(Map.of(
                "status", "not-ready",
                "app", "aiops",
                "reason", "数据库不可用",
                "ts", System.currentTimeMillis()
            ));
        }
    }

    /**
     * 前端路由回退：刷新 /overview、/diagnose 这类前端页面时交给 index.html。
     * 用 RequestDispatcher 直接转发（本类标注 @RestController，不能靠返回视图名）。
     */
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;

    @GetMapping({"/", "/{path:[^\\.]*}", "/websites/certificates", "/websites/templates", "/websites/runtimes", "/websites/caddy"})
    public void forward(HttpServletRequest request, HttpServletResponse response)
            throws IOException, ServletException {
        String uri = request.getRequestURI();
        if (uri.startsWith("/api/") || uri.equals("/api")) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (!WorkspacePage.supports(uri.substring(request.getContextPath().length()))) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType("text/html;charset=UTF-8");
            response.setHeader("Cache-Control","no-store");
            response.getWriter().write(WorkspacePage.missing(teamWorkspace));
            return;
        }
        request.getRequestDispatcher("/index.html").forward(request, response);
    }

    /**
     * 主机详情页是前端多层路由 /hosts/:id，刷新或直接打开时也必须回 index.html。
     *
     * <p>只显式覆盖数字 id 这一种真实存在的路径；其他未知路径、缺失的
     * /assets/*.js 与 /api/* 仍走 404，不会被伪装成 200 的 HTML。
     */
    @GetMapping("/hosts/{id:[0-9]+}")
    public void hostDetail(HttpServletRequest request, HttpServletResponse response)
            throws IOException, ServletException {
        request.getRequestDispatcher("/index.html").forward(request, response);
    }

    // ==================== 文件上传下载（logo） ====================

    @PostMapping("/api/files/logo")
    public ApiResponse<Map<String, Object>> uploadLogo(@RequestParam("file") MultipartFile file,
                                                       HttpServletRequest httpReq) {
        requireAdmin(httpReq);

        String oldFile = config.get(SystemConfigService.KEY_LOGO_FILE);
        String storedName = storage.saveIcon(file);

        Map<String, String> values = new LinkedHashMap<>();
        values.put(SystemConfigService.KEY_LOGO_FILE, storedName);
        values.put(SystemConfigService.KEY_LOGO_TYPE, "image");
        config.setAll(values);

        if (oldFile != null && !oldFile.isBlank() && !oldFile.equals(storedName)) {
            storage.deleteQuietly(oldFile);
        }

        log.info("{} 上传了新的 logo：{}", httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME),
            storedName);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileName", storedName);
        m.put("url", FileStorageService.publicUrl(storedName));
        m.put("logoType", "image");
        return ApiResponse.ok(m);
    }

    @GetMapping("/api/files/{name}")
    public ResponseEntity<org.springframework.core.io.Resource> get(@PathVariable String name) {
        return ResponseEntity.ok()
            .contentType(mediaTypeOf(name))
            .header("Cache-Control", name.startsWith("logo-") ? "public, max-age=86400" : "private, no-store")
            .body(storage.resource(name));
    }

    @PostMapping("/api/files/logo/use-emoji")
    public ApiResponse<Map<String, Object>> useEmoji(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        config.set(SystemConfigService.KEY_LOGO_TYPE, "emoji");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("logoType", "emoji");
        return ApiResponse.ok(m);
    }

    @PostMapping("/api/files/logo/clear")
    public ApiResponse<Void> clearLogo(HttpServletRequest httpReq) {
        requireAdmin(httpReq);
        String oldFile = config.get(SystemConfigService.KEY_LOGO_FILE);

        Map<String, String> values = new LinkedHashMap<>();
        values.put(SystemConfigService.KEY_LOGO_FILE, "");
        values.put(SystemConfigService.KEY_LOGO_TYPE, "emoji");
        config.setAll(values);

        storage.deleteQuietly(oldFile);
        log.info("{} 删除了 logo 图片", httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME));
        return ApiResponse.ok(null);
    }

    private static MediaType mediaTypeOf(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return MediaType.IMAGE_JPEG;
        }
        if (lower.endsWith(".gif")) {
            return MediaType.IMAGE_GIF;
        }
        if (lower.endsWith(".webp")) {
            return MediaType.parseMediaType("image/webp");
        }
        if (lower.endsWith(".ico")) {
            return MediaType.parseMediaType("image/x-icon");
        }
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    private void requireAdmin(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        // 品牌类是「本机面板设置」：个人版任一启用账号都能改，团队版只由平台管理员改
        boolean allowed = identity != null ? identity.canManagePanelSettings(u) : u.isAdmin();
        if (!allowed) {
            throw new BizException(403, "只有管理员可以修改 logo");
        }
    }
}
