package com.aiops.container;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 容器写操作：命令拼装与参数白名单。
 *
 * <p>这里全部是纯字符串断言，不连主机、不需要目标机装 docker。
 * 每一条「拒绝」用例都对应一种真实的注入或提权写法 —— 少一条就等于在目标机上
 * 多一条命令注入路径。参数校验的最后一关在 {@code ManagedArgs}，本类验证的是
 * 「容器模块没有绕开它」。
 */
class ContainerWriteTest {

    private static ContainerService.CreateForm form(String name, String image) {
        return new ContainerService.CreateForm(name, image, null, null, null, null, null, null);
    }

    // ---------------- docker run 命令拼装 ----------------

    @Test
    void buildsMinimalRunCommand() {
        String cmd = ContainerService.buildRunCommand(form("web", "nginx:1.27"));
        assertEquals("docker run -d --name 'web' --restart no 'nginx:1.27' 2>&1", cmd);
    }

    @Test
    void buildsFullRunCommand() {
        ContainerService.CreateForm f = new ContainerService.CreateForm(
            "web",
            "nginx:1.27",
            List.of("8080:80", "8443:443"),
            List.of("/srv/web:/usr/share/nginx/html", "/srv/conf:/etc/nginx/conf.d"),
            List.of("TZ=Asia/Shanghai", "NGINX_HOST=example.com"),
            "unless-stopped",
            "nginx -g 'daemon off;'",
            "静态站");
        String cmd = ContainerService.buildRunCommand(f);

        assertEquals("docker run -d --name 'web' --restart unless-stopped "
            + "-p '8080:80' -p '8443:443' "
            + "-v '/srv/web:/usr/share/nginx/html' -v '/srv/conf:/etc/nginx/conf.d' "
            + "-e 'TZ=Asia/Shanghai' -e 'NGINX_HOST=example.com' "
            + "'nginx:1.27' sh -c 'nginx -g '\\''daemon off;'\\''' 2>&1", cmd);
    }

    @Test
    void defaultRestartIsNoWhenBlank() {
        ContainerService.CreateForm f = new ContainerService.CreateForm(
            "web", "nginx", List.of(), List.of(), List.of(), "  ", null, null);
        assertTrue(ContainerService.buildRunCommand(f).contains("--restart no"));
    }

    @Test
    void commandIsQuotedAsSingleArgument() {
        // 用户在启动命令里写 shell 元字符只影响容器内，不会打穿到宿主机命令行
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "x", "alpine", null, null, null, null, "echo hi; rm -rf /", null));
        assertTrue(cmd.contains("sh -c 'echo hi; rm -rf /'"), cmd);
    }

    @Test
    void commandWithSingleQuoteIsEscaped() {
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "x", "alpine", null, null, null, null, "echo 'hi'", null));
        // 单引号被写成 '\''，整串仍然只是一个参数
        assertTrue(cmd.contains("sh -c 'echo '\\''hi'\\'''"), cmd);
    }

    @Test
    void commandIsOptionalAndBlankIsDropped() {
        String blank = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "x", "alpine", null, null, null, null, "   ", null));
        assertFalse(blank.contains("sh -c"));
        String none = ContainerService.buildRunCommand(form("x", "alpine"));
        assertFalse(none.contains("sh -c"));
    }

    @Test
    void commandOver512CharsRejected() {
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm("x", "alpine", null, null, null, null,
                "a".repeat(513), null)));
    }

    // ---------------- 危险参数 ----------------

    @Test
    void rejectsDockerSocketMount() {
        for (String hostPath : new String[]{"/var/run/docker.sock", "/run/docker.sock"}) {
            BizException e = assertThrows(BizException.class, () ->
                ContainerService.buildRunCommand(new ContainerService.CreateForm(
                    "escape", "alpine", null, List.of(hostPath + ":/sock"), null,
                    null, null, null)));
            assertTrue(e.getMessage().contains("docker socket"), e.getMessage());
        }
    }

    @Test
    void rejectsSystemCriticalMounts() {
        for (String hostPath : new String[]{"/etc", "/boot", "/dev", "/proc", "/sys", "/root"}) {
            assertThrows(BizException.class, () ->
                ContainerService.buildRunCommand(new ContainerService.CreateForm(
                    "evil", "alpine", null, List.of(hostPath + ":/mnt"), null,
                    null, null, null)), "应拒绝挂载 " + hostPath);
            // 子路径同样拒绝
            assertThrows(BizException.class, () ->
                ContainerService.buildRunCommand(new ContainerService.CreateForm(
                    "evil", "alpine", null, List.of(hostPath + "/sub:/mnt"), null,
                    null, null, null)), "应拒绝挂载 " + hostPath + "/sub");
        }
    }

    @Test
    void rejectsRootAndDockerDataDirMount() {
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm("evil", "alpine", null,
                List.of("/:/host"), null, null, null, null)));
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm("evil", "alpine", null,
                List.of("/var/lib/docker:/d"), null, null, null, null)));
    }

    @Test
    void dangerousDockerRunFlagsCannotArriveThroughAnyField() {
        // 这些选项没有对应表单字段；能塞进去的地方只有 name / image / 端口 / 挂载 / 环境变量。
        // name / image / 端口 / 挂载都会被格式校验拒掉；环境变量值里出现类似字符是允许的，
        // 但它会被 quote 包成**一个**参数，docker 只会把它当 KEY 的值，不会变成选项。
        ContainerService.CreateForm base = form("ok", "alpine");
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            form("--privileged", "alpine")));
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            form("ok", "--privileged")));
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            form("ok", "alpine --pid=host")));
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm(base.name(), base.image(),
                List.of("8080:80; --privileged"), null, null, null, null, null)));
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm(base.name(), base.image(), null,
                List.of("/srv/x:/x --cap-add=ALL"), null, null, null, null)));

        // 环境变量值不是参数位：无论校验层是否额外拒绝 `--` 片段，安全属性都必须成立
        // —— 值只能待在 -e 的单引号里，绝不出现独立的 `--security-opt` 参数。
        try {
            String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
                base.name(), base.image(), null, null,
                List.of("A=1 --security-opt=seccomp=unconfined"), null, null, null));
            assertTrue(cmd.contains("-e 'A=1 --security-opt=seccomp=unconfined'"), cmd);
            assertFalse(cmd.contains(" '--security-opt"), cmd);
        } catch (BizException rejected) {
            // 更严格的做法是直接拒绝，同样正确
            assertTrue(rejected.getMessage().contains("--"), rejected.getMessage());
        }
    }

    @Test
    void rejectsShellMetaInName() {
        for (String bad : new String[]{"web;rm -rf /", "web$(id)", "web`id`", "web name", ""}) {
            assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
                form(bad, "alpine")), "应拒绝容器名：" + bad);
        }
    }

    // ---------------- 端口 ----------------

    @Test
    void acceptsValidPortMappings() {
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "web", "nginx", List.of("80:80", "65535:65535"), null, null, null, null, null));
        assertTrue(cmd.contains("-p '80:80' -p '65535:65535'"), cmd);
    }

    @Test
    void rejectsBadPortMappings() {
        for (String bad : new String[]{
            "80", "80:", ":80", "80:80:80", "0:80", "80:0", "65536:80", "80:65536",
            "abc:80", "80:abc", "80:80; rm -rf /",
        }) {
            assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
                new ContainerService.CreateForm("web", "nginx", List.of(bad), null, null,
                    null, null, null)), "应拒绝端口映射：" + bad);
        }
        // 两端多余空格会被裁掉，结果是合法映射而不是拒绝
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "web", "nginx", List.of(" 80 :80 "), null, null, null, null, null));
        assertTrue(cmd.contains("-p '80:80'"), cmd);
    }

    // ---------------- 挂载 ----------------

    @Test
    void rejectsRelativeOrDirtyHostPath() {
        for (String bad : new String[]{
            "data:/data", "/srv/../etc:/data", "/srv/x;id:/data", ":/data",
        }) {
            assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
                new ContainerService.CreateForm("web", "alpine", null, List.of(bad), null,
                    null, null, null)), "应拒绝挂载：" + bad);
        }
    }

    @Test
    void duplicateSlashesAreNormalized() {
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "web", "alpine", null, List.of("/srv//web:/data"), null, null, null, null));
        assertTrue(cmd.contains("-v '/srv/web:/data'"), cmd);
    }

    // ---------------- 环境变量 ----------------

    @Test
    void acceptsValidEnvEntries() {
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "web", "alpine", null, null,
            List.of("MYSQL_ROOT_PASSWORD=s3cret", "EMPTY=", "_A1=x"), null, null, null));
        assertTrue(cmd.contains("-e 'MYSQL_ROOT_PASSWORD=s3cret'"), cmd);
        assertTrue(cmd.contains("-e 'EMPTY='"), cmd);
        assertTrue(cmd.contains("-e '_A1=x'"), cmd);
    }

    @Test
    void rejectsBadEnvEntries() {
        // 注意：空串不在这里 —— bounded() 负责过滤空项（界面上多敲一个回车
        // 不该让整个表单被拒），随后那条断言就是在验证这个语义。
        for (String bad : new String[]{
            "NOEQUAL", "=value", "1BAD=x", "BAD-KEY=x", "BAD KEY=x",
        }) {
            assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
                new ContainerService.CreateForm("web", "alpine", null, null,
                    List.of(bad), null, null, null)), "应拒绝环境变量：" + bad);
        }
        // 空行由 bounded() 过滤掉（界面上多敲一个回车不该让整个表单被拒）
        String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
            "web", "alpine", null, null, List.of("", "A=B;C"), null, null, null));
        assertTrue(cmd.contains("-e 'A=B;C'"), cmd);
        // 值里带 ; 不算注入：整串在单引号里是 -e 的一个值
        assertFalse(cmd.contains(" -e ''"), cmd);
    }

    @Test
    void envValueLengthLimited() {
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm("web", "alpine", null, null,
                List.of("A=" + "x".repeat(1025)), null, null, null)));
    }

    @Test
    void envEntriesOver32Rejected() {
        List<String> env = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            env.add("K" + i + "=v");
        }
        assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
            new ContainerService.CreateForm("web", "alpine", null, null, env, null, null, null)));
    }

    // ---------------- 重启策略 / 镜像 ----------------

    @Test
    void restartPolicyWhitelist() {
        for (String ok : new String[]{"no", "always", "unless-stopped", "on-failure", "ALWAYS"}) {
            String cmd = ContainerService.buildRunCommand(new ContainerService.CreateForm(
                "x", "alpine", null, null, null, ok, null, null));
            assertTrue(cmd.contains("--restart " + ok.toLowerCase()), cmd);
        }
        for (String bad : new String[]{"yes", "always;rm -rf /", "on-failure:3", ""}) {
            if (bad.isEmpty()) {
                continue; // 空串回落到默认 no，不是拒绝
            }
            assertThrows(BizException.class, () -> ContainerService.buildRunCommand(
                new ContainerService.CreateForm("x", "alpine", null, null, null, bad,
                    null, null)), "应拒绝重启策略：" + bad);
        }
    }

    @Test
    void imageFormatValidated() {
        for (String ok : new String[]{"nginx", "nginx:1.27", "halohub/halo:2.26",
            "docker.io/library/nginx:latest",
            // 自建私有仓库带端口：最常见形态，必须支持（见 IMAGE_REF 的注释）
            "registry:5000/app", "127.0.0.1:5000/app:v1",
            "harbor.example.com:8443/proj/api:1.2"}) {
            assertEquals(ok, ContainerService.normalizeImage(ok));
        }
        for (String bad : new String[]{"", "Nginx", "nginx:tag:extra", "-nginx", "nginx;id",
            "nginx\t1.27", "registry:/app", "registry:99999/app", "/app", "app/"}) {
            assertThrows(BizException.class, () -> ContainerService.normalizeImage(bad),
                "应拒绝镜像名：" + bad);
        }
        // 首尾空格会裁掉，不当作拒绝
        assertEquals("nginx", ContainerService.normalizeImage(" nginx "));
    }

    @Test
    void pullRefCombinesImageAndTag() {
        assertEquals("nginx:1.27", ContainerService.pullRef("nginx", "1.27"));
        assertEquals("nginx", ContainerService.pullRef("nginx", ""));
        assertEquals("halohub/halo:latest", ContainerService.pullRef("halohub/halo", "latest"));
        assertThrows(BizException.class, () -> ContainerService.pullRef("nginx:1.27", "1.28"));
        assertThrows(BizException.class, () -> ContainerService.pullRef("nginx", "1.27;id"));
    }
}
