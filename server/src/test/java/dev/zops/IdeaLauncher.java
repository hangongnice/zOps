package dev.zops;

import com.aiops.AiopsApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.context.support.StandardServletEnvironment;
import tools.jackson.databind.ObjectMapper;

/** IDEA 本机调试入口。与应用共用 JVM，可以直接给业务代码打断点，不打进发行包。 */
public final class IdeaLauncher {
    public static void main(String[] args) throws Exception {
        String edition = System.getProperty("zops.idea.edition", "");
        Path runtime = Path.of("").toRealPath();
        if (!("personal".equals(edition) || "enterprise".equals(edition))
                || !runtime.endsWith(Path.of("deploy", "local", edition))) {
            throw new IllegalStateException("请在 IDEA 中选择「智维 · 个人版」或「智维 · 团队版」运行配置。");
        }
        Path helper = runtime.getParent().getParent().getParent().resolve("tools/idea.py");
        if (!Files.isRegularFile(helper)) throw new IllegalStateException("找不到 tools/idea.py");
        Path output = Path.of(IdeaLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Process prepare = new ProcessBuilder("python.exe", "-B", "-X", "utf8", helper.toString(), edition, output.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        byte[] payload;
        try (var pipe = prepare.getInputStream()) {
            payload = pipe.readAllBytes();
        }
        if (prepare.waitFor() != 0) throw new IllegalStateException("请检查上方启动提示。");

        // 密钥只通过子进程管道传入当前进程，不出现在 Run 配置、命令行或日志中。
        Map<String, Object> settings = new LinkedHashMap<>();
        try {
            new ObjectMapper().readTree(payload).properties()
                    .forEach(e -> settings.put(e.getKey(), e.getValue().asString()));
        } catch (RuntimeException invalid) {
            throw new IllegalStateException("无法读取本机配置。");
        } finally {
            java.util.Arrays.fill(payload, (byte) 0);
        }
        if (!edition.equals(settings.get("AIOPS_INSTANCE_EDITION"))) {
            throw new IllegalStateException("本机配置与所选版本不符。");
        }
        // DevTools 初次切换和之后的重启都沿用同一个 JVM。Vite 生命周期跟随 JVM。
        if (IdeaLauncher.class.getClassLoader() == ClassLoader.getSystemClassLoader()
                && !"false".equalsIgnoreCase(System.getProperty("zops.idea.hotreload"))) {
            startVite(helper.getParent().getParent().resolve("web"), edition);
        }
        var environment = new StandardServletEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("localIdea", settings));
        var app = new SpringApplication(AiopsApplication.class);
        app.setEnvironment(environment);
        app.setDefaultProperties(Map.of("spring.devtools.livereload.enabled", "false",
            "spring.devtools.restart.poll-interval", "2s",
            "spring.devtools.restart.quiet-period", "1s"));
        app.run();
    }

    private static void startVite(Path web, String edition) {
        try {
            ProcessBuilder builder = new ProcessBuilder("node.exe", "idea-dev.mjs", edition)
                .directory(web.toFile()).redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .redirectError(ProcessBuilder.Redirect.INHERIT);
            builder.environment().keySet().removeIf(key -> key.startsWith("AIOPS_")
                || key.startsWith("SPRING_") || key.startsWith("MYSQL_"));
            Process vite = builder.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { vite.getOutputStream().close(); } catch (java.io.IOException ignored) {}
                try {
                    if (!vite.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) vite.destroy();
                } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }, "zops-vite-stop"));
        } catch (java.io.IOException e) {
            System.err.println("无法启动 Vite，请检查 Node.js。仍可使用后端端口访问已构建页面。");
        }
    }
}
