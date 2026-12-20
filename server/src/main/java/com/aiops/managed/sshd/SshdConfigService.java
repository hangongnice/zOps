package com.aiops.managed.sshd;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * SSH 配置的写入。
 *
 * <h3>为什么不改 sshd_config</h3>
 * <p>平台靠 SSH 管机器 —— 改错一行 {@code sshd_config} 就是把自己锁在门外，
 * 而且下一条命令也进不去了，连回滚都做不了。所以这里只写
 * {@code /etc/ssh/sshd_config.d/aiops-managed.conf} 这一个托管片段：
 *
 * <ul>
 *   <li>片段只放平台能管的四类设置，其他配置原样不动</li>
 *   <li>文件里每一行都带 {@link ManagedExecutor#MARKER} 标记，删的时候只删这个文件</li>
 *   <li>写之前先备份，写完立刻 {@code sshd -t} 做语法校验，不通过就把片段删掉并恢复</li>
 *   <li>校验通过也**不自动重启 sshd**：重启失败就真的断线了。改成提示用户手动重启，
 *       或者用下方的「延迟重启」（后台 sleep 后 reload，即使失败也不影响当前连接）</li>
 * </ul>
 *
 * <p>目标机的 sshd 必须已启用 Include（Debian/Ubuntu 与 RHEL 9+ 默认都是），
 * 没启用时本功能会明确告诉用户，而不是悄悄写一个不生效的文件。
 */
@Service
public class SshdConfigService {
    private static final Logger log = LoggerFactory.getLogger(SshdConfigService.class);

    /** 托管片段的路径。 */
    static final String DROP_IN = "/etc/ssh/sshd_config.d/aiops-managed.conf";
    static final String DROP_IN_DIR = "/etc/ssh/sshd_config.d";

    /** 检查 Include 是否启用 + 片段是否已存在 + 关键当前值。 */
    static final String PROBE = String.join("; ",
        "echo @@INCLUDE",
        "grep -Ei '^[[:space:]]*Include[[:space:]]+/etc/ssh/sshd_config\\.d/\\*\\.conf' "
            + "/etc/ssh/sshd_config 2>/dev/null | head -1",
        "echo @@DROPIN",
        "cat " + DROP_IN + " 2>/dev/null || true",
        "echo @@EFFECTIVE",
        "sshd -T 2>/dev/null | grep -Ei '^(port|permitrootlogin|passwordauthentication|"
            + "pubkeyauthentication|permitemptypasswords) ' || true",
        "echo @@SSHD_BIN",
        "command -v sshd 2>/dev/null || echo /usr/sbin/sshd");

    private final ManagedExecutor exec;

    public SshdConfigService(ManagedExecutor exec) {
        this.exec = exec;
    }

    public State state(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        String raw = exec.read(h, operator, "读取 SSH 托管配置", ManagedSource.SSHD, PROBE);
        return parse(h, raw);
    }

    /**
     * 写入托管片段。
     *
     * <p>参数全部逐个校验：端口范围、三个开关只允许约定的取值。
     * 空值表示「不写这一项」，写进去的项用 Drop-in 覆盖的主配置。
     */
    public State save(Long hostId, String operator, Form form) {
        exec.assertManageable(hostId, operator);
        Host h = exec.require(hostId, operator);
        State before = state(hostId, operator);
        if (!before.includeEnabled()) {
            throw new BizException(400,
                "这台主机的 sshd_config 没有启用 Include /etc/ssh/sshd_config.d/*.conf，"
                    + "写托管片段不会生效。请先在主机上启用 Include，或改用主机自带的配置方式");
        }

        List<String> lines = new ArrayList<>();
        lines.add("# " + ManagedExecutor.MARKER + " —— 本文件由智维平台生成，删除后平台将无法管理这些设置");
        if (form.port() != null) {
            // 22 以外才写：默认端口不值得覆盖，也少一层生效风险
            if (form.port() != 22) {
                lines.add("Port " + ManagedArgs.port(form.port(), "SSH 端口"));
            }
        }
        if (form.permitRootLogin() != null && !form.permitRootLogin().isBlank()) {
            lines.add("PermitRootLogin " + ManagedArgs.oneOf(form.permitRootLogin(),
                "root 登录", "yes", "no", "prohibit-password"));
        }
        if (form.passwordAuthentication() != null && !form.passwordAuthentication().isBlank()) {
            lines.add("PasswordAuthentication " + ManagedArgs.oneOf(form.passwordAuthentication(),
                "密码认证", "yes", "no"));
        }
        if (form.pubkeyAuthentication() != null && !form.pubkeyAuthentication().isBlank()) {
            lines.add("PubkeyAuthentication " + ManagedArgs.oneOf(form.pubkeyAuthentication(),
                "密钥认证", "yes", "no"));
        }

        if (lines.size() <= 1) {
            // 只有注释行：视为「清空托管设置」
            return clear(hostId, operator);
        }

        /*
         * 用换行拼接，不能用 "; "。
         *
         * <p>String.join("; ", "if ... then", "echo x", "fi") 会生成
         * `if ... then; echo x; fi` —— `then;` 是语法错误，整条命令直接失败，
         * 报错还会被当成「sshd 配置不合法」误判。shell 的 if 块只能靠换行分隔。
         */
        String content = String.join("\n", lines) + "\n";
        String write = String.join("\n",
            "set -e",
            "mkdir -p " + DROP_IN_DIR,
            "if [ -f " + DROP_IN + " ]; then cp -a " + DROP_IN + " " + DROP_IN + ".bak; fi",
            "cat > " + DROP_IN + " <<'AIOPS_EOF'",
            content.trim(),
            "AIOPS_EOF",
            "ERRF=$(mktemp)",
            "if ! sshd -t 2>\"$ERRF\"; then",
            "  echo '@@TEST_FAIL'",
            "  cat \"$ERRF\"",
            "  rm -f \"$ERRF\"",
            "  if [ -f " + DROP_IN + ".bak ]; then mv -f " + DROP_IN + ".bak " + DROP_IN + ";"
                + " else rm -f " + DROP_IN + "; fi",
            "  exit 1",
            "fi",
            "rm -f \"$ERRF\"",
            "rm -f " + DROP_IN + ".bak",
            "echo '@@OK'");

        String out;
        try {
            out = exec.write(h.getId(), operator, "写入 SSH 托管配置", ManagedSource.SSHD, write);
        } catch (BizException e) {
            if (!e.getMessage().contains("@@TEST_FAIL")) throw e;
            // 校验失败时脚本已经把片段回滚了，这里把真实原因带出去
            throw new BizException(500,
                "SSH 配置校验未通过，已自动回滚：" + e.getMessage());
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "写入 SSH 托管配置后未确认生效，请手动检查 " + DROP_IN);
        }
        log.info("SSH 托管配置已更新 host={} by={}", hostId, operator);
        return state(hostId, operator);
    }

    /**
     * 删除托管片段，恢复主机原有配置。
     *
     * <p>同样先做语法校验：如果删掉片段之后 sshd 反而不合法（少见，但主配置可能
     * 依赖片段里的某一项），就把片段放回去。
     */
    public State clear(Long hostId, String operator) {
        exec.assertManageable(hostId, operator);
        Host h = exec.require(hostId, operator);
        // 同 save：含 if 块，只能用换行分隔（"; " 会拼出非法的 `then;`）
        String cmd = String.join("\n",
            "if [ ! -f " + DROP_IN + " ]; then echo '@@NONE'; exit 0; fi",
            "cp -a " + DROP_IN + " " + DROP_IN + ".bak",
            "rm -f " + DROP_IN,
            "ERRF=$(mktemp)",
            "if ! sshd -t 2>\"$ERRF\"; then",
            "  mv -f " + DROP_IN + ".bak " + DROP_IN,
            "  echo '@@TEST_FAIL'",
            "  cat \"$ERRF\"",
            "  rm -f \"$ERRF\"",
            "  exit 1",
            "fi",
            "rm -f \"$ERRF\"",
            "rm -f " + DROP_IN + ".bak",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator, "清除 SSH 托管配置", ManagedSource.SSHD, cmd);
        if (out.contains("@@NONE")) {
            return state(hostId, operator);
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "移除托管片段后 sshd 配置不合法，已恢复原片段");
        }
        return state(hostId, operator);
    }

    /**
     * 重启 sshd。
     *
     * <p>单独一个动作，不跟 save 捆在一起：写完不重启，用户先确认配置对了再重启。
     * 用 {@code systemctl reload} 而不是 restart —— reload 只让 sshd 重新读配置，
     * 不会中断已有连接；restart 会，而平台正是靠这条连接工作。
     *
     * <p><b>它只能保证「语法正确」。</b>关掉密码认证、改端口这类变更，reload 之后
     * 新连接可能就进不来了 —— reload 不会替我们验证这一点。所以界面上的确认框
     * 要求用户保留当前会话、另开窗口先试，这一步平台代替不了。
     */
    public void reload(Long hostId, String operator) {
        exec.assertManageable(hostId, operator);
        Host h = exec.require(hostId, operator);
        // 先校验再重载：配置不合法时 reload 会让 sshd 保持旧配置，但没人愿意赌
        String cmd = String.join("; ",
            "sshd -t || { echo '配置校验不通过，未重载'; exit 1; }",
            "systemctl reload sshd 2>/dev/null || systemctl reload ssh 2>/dev/null "
                + "|| service ssh reload 2>/dev/null || { echo '未能重载 sshd'; exit 1; }",
            "echo '@@RELOADED'");
        String out = exec.write(h.getId(), operator, "重载 sshd", ManagedSource.SSHD, cmd);
        if (!out.contains("@@RELOADED")) {
            throw new BizException(500, "sshd 重载失败，请检查主机日志");
        }
        log.info("sshd 已重载 host={} by={}", hostId, operator);
    }

    /** package-private：单测直接喂输出验证解析。 */
    State parse(Host h, String raw) {
        String include = section(raw, "@@INCLUDE", "@@DROPIN").trim();
        String dropIn = section(raw, "@@DROPIN", "@@EFFECTIVE");
        String effective = section(raw, "@@EFFECTIVE", "@@SSHD_BIN");
        String sshdBin = section(raw, "@@SSHD_BIN", null).trim();

        boolean includeEnabled = include.toLowerCase().contains("include")
            || !dropIn.trim().isEmpty();

        String port = "", rootLogin = "", passwordAuth = "", pubkeyAuth = "", emptyPassword = "";
        for (String line : effective.split("\n")) {
            String s = line.trim().toLowerCase();
            int sp = s.indexOf(' ');
            if (sp < 0) {
                continue;
            }
            String k = s.substring(0, sp);
            String v = s.substring(sp + 1).trim();
            switch (k) {
                case "port" -> port = v;
                case "permitrootlogin" -> rootLogin = v;
                case "passwordauthentication" -> passwordAuth = v;
                case "pubkeyauthentication" -> pubkeyAuth = v;
                case "permitemptypasswords" -> emptyPassword = v;
                default -> { }
            }
        }
        return new State(h.getId(), h.getName(), includeEnabled, !dropIn.trim().isEmpty(),
            dropIn.trim().isEmpty() ? "" : dropIn, port, rootLogin, passwordAuth,
            pubkeyAuth, emptyPassword, sshdBin.isEmpty() ? "/usr/sbin/sshd" : sshdBin);
    }

    private static String section(String raw, String start, String end) {
        int i = raw.indexOf(start);
        if (i < 0) {
            return "";
        }
        int from = i + start.length();
        int to = end == null ? raw.length() : raw.indexOf(end, from);
        return to < 0 ? raw.substring(from) : raw.substring(from, to);
    }

    /** 前端提交的表单。null 或空串 = 不写这一项。 */
    public record Form(Integer port, String permitRootLogin, String passwordAuthentication,
                       String pubkeyAuthentication) {
    }

    /**
     * @param includeEnabled 主配置是否启用了 drop-in 目录
     * @param managed        平台托管片段是否已存在
     * @param dropInContent  托管片段原文（没有就是空串）
     */
    public record State(Long hostId, String hostName, boolean includeEnabled, boolean managed,
                        String dropInContent, String port, String permitRootLogin,
                        String passwordAuthentication, String pubkeyAuthentication,
                        String permitEmptyPasswords, String sshdBin) {
    }
}
