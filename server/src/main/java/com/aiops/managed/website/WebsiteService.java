package com.aiops.managed.website;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Nginx 站点的托管写入。
 *
 * <h3>与 sshd 模块同一套路数</h3>
 * <ol>
 *   <li>只写 {@code /etc/nginx/conf.d/aiops-{name}.conf}，绝不改 {@code nginx.conf}
 *       与主机上既有的站点文件</li>
 *   <li>写之前备份、写之后 {@code nginx -t}，不通过就恢复备份并把 nginx 的原文报出去</li>
 *   <li>校验通过也不自动 reload —— 单独一个动作，让用户先确认</li>
 *   <li>删除只认 {@code aiops-} 前缀的两个文件（{@code .conf} 与 {@code .conf.disabled}）</li>
 * </ol>
 *
 * <h3>为什么「写之前先测一次 nginx -t」</h3>
 * <p>如果主机上本来就有别的配置写坏了，那么本次写入必然失败。不先测一次的话，
 * 用户会看到一份和我们刚写的文件毫不相关的报错，然后反复重试。先测能把
 * 「这台机器本来就不合法」和「我们写坏了」分开说清楚。
 *
 * <p>命令全部交给 {@link ManagedExecutor}，参数逐个过 {@link ManagedArgs} 与
 * {@link WebsiteConfig} 的白名单，不拼接任何用户原文。
 */
@Service
public class WebsiteService {
    private static final Logger log = LoggerFactory.getLogger(WebsiteService.class);

    private static final int MAX_LOG_LINES = 500;

    private static final String PROBE_COMPLETE = "@@WEBSITE_PROBE_COMPLETE";
    /** 一次探测：nginx 是否存在 / 版本 / 运行状态 / 平台站点文件全文。 */
    static final String PROBE = String.join("\n",
        "echo '@@NGINX_BIN'",
        "nginx_bin=$(command -v nginx 2>/dev/null || true)",
        "printf '%s\\n' \"$nginx_bin\"",
        "echo '@@NGINX_VER'",
        "nginx -v 2>&1 || true",
        // 应用商店装的 nginx 跑在容器里：主机上没有 nginx 可执行文件，但容器把
        // 宿主机的 /etc/nginx/conf.d 挂进来。这里一并探测，两种装法都能管。
        "ctr=$(docker ps -a --filter 'label=com.docker.compose.project=nginx'"
            + " --format '{{.Names}}' 2>/dev/null | head -n1)",
        "echo '@@NGINX_CTR'",
        "echo \"$ctr\"",
        "echo '@@NGINX_CTR_RUN'",
        "docker ps --filter 'label=com.docker.compose.project=nginx'"
            + " --format '{{.Names}}' 2>/dev/null | head -n1",
        "echo '@@NGINX_CTR_VER'",
        "[ -z \"$ctr\" ] || docker exec \"$ctr\" nginx -v 2>&1 || true",
        "echo '@@NGINX_CTR_MOUNTS'",
        "[ -z \"$ctr\" ] || docker inspect -f '{{range .Mounts}}|{{.Destination}}{{end}}|'"
            + " \"$ctr\" 2>/dev/null || true",
        "echo '@@NGINX_ACTIVE'",
        "nginx_active=$(systemctl is-active nginx 2>/dev/null || true)",
        // 手动启动时，只有当前挂载命名空间中同一个 nginx 可执行文件的主进程才算本机实例。
        "if [ \"$nginx_active\" != active ] && [ -n \"$nginx_bin\" ]; then",
        "  for comm in /proc/[0-9]*/comm; do",
        "    IFS= read -r process 2>/dev/null < \"$comm\" || continue",
        "    [ \"$process\" = nginx ] || continue",
        "    proc=${comm%/comm}",
        "    [ \"$nginx_bin\" -ef \"$proc/exe\" ] && [ /proc/self/ns/mnt -ef \"$proc/ns/mnt\" ] || continue",
        "    if tr '\\000' ' ' 2>/dev/null < \"$proc/cmdline\" | grep -q '^nginx: master process '; then",
        "      nginx_active=active; break",
        "    fi",
        "  done",
        "fi",
        "printf '%s\\n' \"$nginx_active\"",
        "echo '@@CONF_DIR'",
        "if [ -d " + WebsiteConfig.CONF_DIR + " ]; then echo yes; else echo no; fi",
        "echo '@@FILES'",
        "for f in " + WebsiteConfig.CONF_DIR + "/" + WebsiteConfig.FILE_PREFIX
            + "*.conf " + WebsiteConfig.CONF_DIR + "/" + WebsiteConfig.FILE_PREFIX
            + "*.conf.disabled; do",
        "  [ -f \"$f\" ] || continue",
        "  echo \"@@FILE $f\"",
        "  cat \"$f\" || exit 1",
        "  printf '\\n'",
        "done",
        "echo '" + PROBE_COMPLETE + "'");

    private final ManagedExecutor exec;
    private final WebsiteRepo repo;

    public WebsiteService(ManagedExecutor exec, WebsiteRepo repo) {
        this.exec = exec;
        this.repo = repo;
    }

    // ==================== 读 ====================

    public WebsiteModels.State state(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        String raw = exec.read(h, operator, "读取网站列表", ManagedSource.WEBSITE, PROBE);
        String output = raw == null ? "" : raw.stripTrailing();
        String end = "\n" + PROBE_COMPLETE;
        if (!output.startsWith("@@NGINX_BIN\n") || !output.endsWith(end)) {
            throw new BizException(502, "未能完整读取目标主机的网站配置，请检查连接和配置文件权限后刷新");
        }
        return parseState(h, output.substring(0, output.length() - end.length()));
    }

    public WebsiteModels.Detail detail(Long hostId, String operator, String name) {
        String site = ManagedArgs.name(name, "站点名");
        Host h = exec.require(hostId, operator);
        WebsiteModels.State st = state(hostId, operator);
        WebsiteModels.Site target = st.sites().stream()
            .filter(s -> s.name().equals(site))
            .findFirst()
            .orElseThrow(() -> new BizException(404, "这家主机上没有名为 " + site + " 的平台站点"));
        // 配置原文与日志一次读完：详情页每多点一次都是一次 SSH 握手
        String raw = exec.read(h, operator, "读取站点详情", ManagedSource.WEBSITE, detailCommand(site, 100));
        Map<String, List<String>> parts = splitLogs(raw);
        return new WebsiteModels.Detail(target,
            section(raw, "@@CONFIG", "@@LOG"),
            parts.getOrDefault("access", List.of()),
            parts.getOrDefault("error", List.of()));
    }

    /** 访问 / 错误日志尾部。只读平台自己的日志文件。 */
    public WebsiteModels.Logs logs(Long hostId, String operator, String name, Integer lines) {
        String site = ManagedArgs.name(name, "站点名");
        int n = lines == null ? 100 : Math.max(1, Math.min(lines, MAX_LOG_LINES));
        Host h = exec.require(hostId, operator);
        String cmd = String.join("\n",
            "for f in /var/log/nginx/" + WebsiteConfig.FILE_PREFIX + site + ".access.log"
                + " /var/log/nginx/" + WebsiteConfig.FILE_PREFIX + site + ".error.log; do",
            "  echo \"@@LOG $f\"",
            "  tail -n " + n + " \"$f\" 2>/dev/null || true",
            "done");
        String raw = exec.read(h, operator, "读取站点日志", ManagedSource.WEBSITE, cmd);
        Map<String, List<String>> parts = splitLogs(raw);
        return new WebsiteModels.Logs(
            parts.getOrDefault("access", List.of()),
            parts.getOrDefault("error", List.of()));
    }

    /** 配置原文 + 两份日志尾部，一条命令读完。 */
    private static String detailCommand(String site, int lines) {
        return String.join("\n",
            "echo '@@CONFIG'",
            "cat " + WebsiteConfig.configPath(site) + " 2>/dev/null || "
                + "cat " + WebsiteConfig.disabledPath(site) + " 2>/dev/null || true",
            "for f in /var/log/nginx/" + WebsiteConfig.FILE_PREFIX + site + ".access.log"
                + " /var/log/nginx/" + WebsiteConfig.FILE_PREFIX + site + ".error.log; do",
            "  echo \"@@LOG $f\"",
            "  tail -n " + lines + " \"$f\" 2>/dev/null || true",
            "done");
    }

    // ==================== 建站 ====================

    public WebsiteModels.State create(Long hostId, String operator, WebsiteModels.Form form) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        WebsiteConfig.Spec spec = specOf(form);
        WebsiteModels.State before = state(hostId, operator);
        requireNginx(before);
        if (before.sites().stream().anyMatch(s -> s.name().equals(spec.name()))) {
            throw new BizException(400, "这家主机上已有同名站点：" + spec.name());
        }

        String content = WebsiteConfig.build(spec);
        writeConfig(h, operator, before, spec, content, "创建站点 " + spec.name(),
            WebsiteConfig.configPath(spec.name()), true);

        saveMetadataAfterRemote(hostId, operator, spec, "创建");
        log.info("站点已创建 host={} name={} by={}", hostId, spec.name(), operator);
        return refreshAfterRemote(hostId, operator, "创建");
    }

    /**
     * 改站：只改平台托管的字段（域名、根目录/上游、端口），文件整份重写。
     *
     * <p>不理解「用户手工往托管文件里加的配置」——那是文件的作者问题，不是平台丢数据：
     * 每份文件第一行都写明「保存站点时整份重写」。
     */
    public WebsiteModels.State update(Long hostId, String operator, String name,
                                      WebsiteModels.Form form) {
        String site = ManagedArgs.name(name, "站点名");
        Host h = exec.require(hostId, operator);
        WebsiteModels.State before = state(hostId, operator);
        requireNginx(before);
        WebsiteModels.Site existing = before.sites().stream()
            .filter(s -> s.name().equals(site))
            .findFirst()
            .orElseThrow(() -> new BizException(404, "这家主机上没有名为 " + site + " 的平台站点"));

        WebsiteModels.Form fixed = new WebsiteModels.Form(site,
            form == null ? null : form.domains(), form == null ? null : form.type(),
            form == null ? null : form.rootPath(), form == null ? null : form.upstream(),
            form == null ? null : form.port());
        // 类型与证书状态沿用当前文件：改站不负责签发/撤销证书
        WebsiteConfig.Spec spec = specOf(fixed);
        WebsiteConfig.Spec withSsl = new WebsiteConfig.Spec(spec.name(), spec.domains(),
            spec.type(), spec.rootPath(), spec.upstream(), spec.port(), existing.ssl());
        String content = WebsiteConfig.build(withSsl);
        writeConfig(h, operator, before, withSsl, content, "修改站点 " + site,
            existing.enabled() ? WebsiteConfig.configPath(site) : WebsiteConfig.disabledPath(site), false);

        saveMetadataAfterRemote(hostId, operator, withSsl, "修改");
        log.info("站点已修改 host={} name={} by={}", hostId, site, operator);
        return refreshAfterRemote(hostId, operator, "修改");
    }

    // ==================== 删站 ====================

    public WebsiteModels.State delete(Long hostId, String operator, String name) {
        exec.assertWritable(hostId, operator);
        String site = ManagedArgs.name(name, "站点名");
        Host h = exec.require(hostId, operator);
        WebsiteModels.State before = state(hostId, operator);
        WebsiteModels.Site target = before.sites().stream()
            .filter(s -> s.name().equals(site))
            .findFirst()
            .orElseThrow(() -> new BizException(404, "这家主机上没有名为 " + site + " 的平台站点"));
        String actual = target.enabled()
            ? WebsiteConfig.configPath(site) : WebsiteConfig.disabledPath(site);
        String other = target.enabled()
            ? WebsiteConfig.disabledPath(site) : WebsiteConfig.configPath(site);
        String cmd = String.join("\n",
            "set -e",
            "actual=" + ManagedArgs.quote(actual),
            "other=" + ManagedArgs.quote(other),
            "if [ ! -f \"$actual\" ] || [ -L \"$actual\" ] || [ -e \"$other\" ] || [ -L \"$other\" ]; then",
            "  echo '@@WEBSITE_DELETE_CONFLICT' >&2; exit 1",
            "fi",
            "backup=$(mktemp -d \"$actual.aiops-del.XXXXXXXX\")",
            "if ! cp -a -- \"$actual\" \"$backup/config\"; then",
            "  echo '@@WEBSITE_DELETE_BACKUP_FAILED' >&2; exit 1",
            "fi",
            "rm -- \"$actual\"",
            "if ! " + testCmd(before) + " >/dev/null; then",
            "  if mv -nT -- \"$backup/config\" \"$actual\" && [ ! -e \"$backup/config\" ]; then",
            "    rmdir -- \"$backup\" || true",
            "    echo '@@WEBSITE_DELETE_RESTORED' >&2",
            "  else",
            "    printf '备份保留在 %s/config\\n' \"$backup\" >&2",
            "    echo '@@WEBSITE_DELETE_RESTORE_FAILED' >&2",
            "  fi",
            "  exit 1",
            "fi",
            "rm -- \"$backup/config\"",
            "rmdir -- \"$backup\"",
            "echo '@@OK'");
        String out;
        try {
            out = exec.write(h.getId(), operator, "删除站点 " + site, ManagedSource.WEBSITE, cmd, 120);
        } catch (BizException e) {
            String detail = e.getMessage() == null ? "" : e.getMessage().stripTrailing();
            String last = detail.substring(detail.lastIndexOf('\n') + 1);
            switch (last) {
                case "@@WEBSITE_DELETE_CONFLICT" -> throw new BizException(409, "站点文件已变化或同时存在启用和停用副本，未删除；请刷新核对");
                case "@@WEBSITE_DELETE_BACKUP_FAILED" -> throw new BizException(500, "站点配置备份失败，未删除；请检查目标主机磁盘空间和权限");
                case "@@WEBSITE_DELETE_RESTORED" -> throw new BizException(500, "删除后 nginx 校验失败，原站点配置已恢复");
                case "@@WEBSITE_DELETE_RESTORE_FAILED" -> throw new BizException(500,
                    "删除后 nginx 校验失败，自动恢复未完成。" + detail.substring(0, detail.length() - last.length()).trim());
                default -> throw remoteOutcomeUnknown("删除站点", e);
            }
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "删除站点后未确认 nginx 配置状态，请手动执行 nginx -t 检查");
        }
        try {
            repo.findByHostIdAndName(hostId, site).ifPresent(repo::delete);
        } catch (RuntimeException e) {
            log.warn("站点已删除但平台记录更新失败 host={} name={} error={}", hostId, site, e.getClass().getSimpleName());
            throw new BizException(500, "站点已在目标主机删除，但平台记录更新失败，请刷新核对后再操作");
        }
        log.info("站点已删除 host={} name={} by={}", hostId, site, operator);
        return refreshAfterRemote(hostId, operator, "删除");
    }

    // ==================== 启停 ====================

    /**
     * 启用 / 停用：把 {@code .conf} 与 {@code .conf.disabled} 互相改名。
     *
     * <p>改名而不是删内容：停用只是让 nginx 不加载它，想恢复时不必重建配置。
     * 改名后同样做 {@code nginx -t}，不通过就改回去。
     */
    public WebsiteModels.State setEnabled(Long hostId, String operator, String name,
                                          boolean enabled) {
        String site = ManagedArgs.name(name, "站点名");
        Host h = exec.require(hostId, operator);
        WebsiteModels.State before = state(hostId, operator);
        WebsiteModels.Site target = before.sites().stream()
            .filter(s -> s.name().equals(site))
            .findFirst()
            .orElseThrow(() -> new BizException(404, "这家主机上没有名为 " + site + " 的平台站点"));
        if (target.enabled() == enabled) {
            return before;
        }
        String from = enabled ? WebsiteConfig.disabledPath(site) : WebsiteConfig.configPath(site);
        String to = enabled ? WebsiteConfig.configPath(site) : WebsiteConfig.disabledPath(site);
        String test = testCmd(before);
        String cmd = String.join("\n",
            "if [ ! -f " + from + " ]; then echo '@@MISSING' >&2; exit 1; fi",
            "mv -f " + from + " " + to,
            "if ! err=$(" + test + " 2>&1 >/dev/null); then",
            "  printf '%s\\n' \"$err\" >&2",
            "  mv -f " + to + " " + from,
            "  echo '已改回原状态' >&2",
            "  exit 1",
            "fi",
            "echo '@@OK'");
        String out;
        try {
            out = exec.write(h.getId(), operator,
                (enabled ? "启用站点 " : "停用站点 ") + site, ManagedSource.WEBSITE, cmd, 120);
        } catch (BizException e) {
            throw remoteOutcomeUnknown(enabled ? "启用站点" : "停用站点", e);
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "切换站点状态后未确认生效，请手动检查 " + to);
        }
        log.info("站点{} host={} name={} by={}", enabled ? "已启用" : "已停用", hostId, site, operator);
        return refreshAfterRemote(hostId, operator, enabled ? "启用" : "停用");
    }

    // ==================== 重载 ====================

    /**
     * 重载 nginx。单独一个动作，不跟建站捆在一起。
     *
     * <p>配置不合法时 reload 本身会失败，nginx 会保留旧配置继续服务；
     * 但这里仍然先 {@code nginx -t}，把「配置不合法」和「服务起不来」分成两句话说。
     */
    public void reload(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        WebsiteModels.State st = state(hostId, operator);
        requireNginx(st);
        String cmd = String.join("\n",
            testCmd(st) + " || { echo '配置校验不通过，未重载' >&2; exit 1; }",
            reloadCmd(st)
                + " || { echo '未能重载 nginx（没有 systemd 单元且 nginx 主进程不在？）' >&2; exit 1; }",
            "echo '@@RELOADED'");
        String out = exec.write(h.getId(), operator, "重载 nginx", ManagedSource.WEBSITE, cmd, 120);
        if (!out.contains("@@RELOADED")) {
            throw new BizException(500, "nginx 重载失败，请检查主机日志");
        }
        log.info("nginx 已重载 host={} by={}", hostId, operator);
    }

    // ==================== 自签证书 ====================

    /**
     * 给站点签一张自签证书并切到 HTTPS。
     *
     * <p>只做自签：Let's Encrypt 需要 ACME 客户端 + 域名公网可达 + 80/443 对外，
     * 三者平台都无法保证，半成品比没有更危险（浏览器直接报错、站点打不开）。
     *
     * <p>证书私钥 {@code chmod 600}，目录 {@code chmod 700}；nginx 以 root 启动，
     * 子进程降权后仍能读到自己的证书。
     */
    public WebsiteModels.State certificate(Long hostId, String operator, String name) {
        return installCertificate(hostId, operator, name, null);
    }

    public WebsiteModels.State importCertificate(Long hostId, String operator, String name, WebsiteCertificate.Import input) {
        if (input == null) throw new BizException(400, "请提供证书和私钥");
        return installCertificate(hostId, operator, name, input);
    }

    public WebsiteCertificate.Info certificateInfo(Long hostId, String operator, String name) {
        String site = ManagedArgs.name(name, "站点名");
        Host h = exec.require(hostId, operator);
        WebsiteModels.Site target = state(hostId, operator).sites().stream().filter(x -> x.name().equals(site))
            .findFirst().orElseThrow(() -> new BizException(404, "站点不存在"));
        if (!target.ssl()) throw new BizException(404, "此站点未配置 HTTPS");
        String path = WebsiteConfig.sslDir(site) + "/cert.pem";
        String raw = exec.read(h, operator, "读取证书信息", ManagedSource.WEBSITE,
            "[ ! -L " + ManagedArgs.quote(path) + " ] && head -c 131073 " + ManagedArgs.quote(path)
                + " && printf '\n@@CERT_COMPLETE'");
        if (raw == null || !raw.stripTrailing().endsWith("@@CERT_COMPLETE"))
            throw new BizException(502, "无法完整读取证书，请检查文件和主机连接");
        return WebsiteCertificate.info(raw.substring(0, raw.lastIndexOf("@@CERT_COMPLETE")).trim());
    }

    private WebsiteModels.State installCertificate(Long hostId, String operator, String name, WebsiteCertificate.Import input) {
        exec.assertWritable(hostId, operator);
        String site = ManagedArgs.name(name, "站点名");
        Host h = exec.require(hostId, operator);
        WebsiteModels.State before = state(hostId, operator);
        requireNginx(before);
        WebsiteModels.Site target = before.sites().stream().filter(s -> s.name().equals(site))
            .findFirst().orElseThrow(() -> new BizException(404, "站点不存在"));
        if (target.domains().isEmpty()) throw new BizException(400, "站点没有域名，无法配置证书");
        if (input != null) WebsiteCertificate.validate(input, target.domains());
        String path = target.enabled() ? WebsiteConfig.configPath(site) : WebsiteConfig.disabledPath(site);
        WebsiteConfig.Spec spec = new WebsiteConfig.Spec(site, target.domains(), target.type(),
            target.rootPath(), target.upstream(), target.port(), true);
        String cmd = WebsiteCertificate.script(site, path, WebsiteConfig.build(spec), testCmd(before), target.domains(), input);
        String action = input == null ? "签发自签证书 " : "导入 HTTPS 证书 ";
        String out;
        try {
            out = input == null
                ? exec.write(h.getId(), operator, action + site, ManagedSource.WEBSITE, cmd, 180)
                : exec.runWriteScript(h.getId(), operator, h.getHostKeyFp(), h.getTeamId(), action + site,
                    ManagedSource.WEBSITE, cmd.getBytes(StandardCharsets.UTF_8), 180);
        } catch (BizException e) { throw remoteOutcomeUnknown("配置 HTTPS 证书", e); }
        if (out == null || !out.contains("@@OK")) throw new BizException(500, "证书配置结果未确认，请刷新核对主机状态");
        saveMetadataAfterRemote(hostId, operator, spec, "配置 HTTPS 证书");
        return refreshAfterRemote(hostId, operator, "配置 HTTPS 证书");
    }

    // ==================== 内部 ====================

    private void saveMetadataAfterRemote(Long hostId, String operator, WebsiteConfig.Spec spec, String action) {
        try {
            Website record = repo.findByHostIdAndName(hostId, spec.name()).orElseGet(Website::new);
            record.setHostId(hostId);
            record.setName(spec.name());
            record.setDomains(String.join(",", spec.domains()));
            record.setSiteType(spec.type());
            record.setRootPath(spec.rootPath());
            record.setUpstream(spec.upstream());
            record.setPort(spec.port());
            record.setSslEnabled(spec.ssl());
            if (record.getId() == null) {
                record.setCreatedBy(operator);
            }
            repo.save(record);
        } catch (RuntimeException e) {
            log.warn("站点操作已完成但平台记录保存失败 host={} name={} error={}",
                hostId, spec.name(), e.getClass().getSimpleName());
            throw new BizException(500, "站点已在目标主机" + action + "，但平台记录保存失败，请刷新核对后再操作");
        }
    }

    private WebsiteModels.State refreshAfterRemote(Long hostId, String operator, String action) {
        try {
            return state(hostId, operator);
        } catch (RuntimeException e) {
            log.warn("站点操作已完成但刷新失败 host={} error={}", hostId, e.getClass().getSimpleName());
            throw new BizException(502, "站点已在目标主机" + action + "，但状态刷新失败，请刷新后核对");
        }
    }

    private static BizException remoteOutcomeUnknown(String action, BizException cause) {
        if (cause.getCode() >= 400 && cause.getCode() < 500) {
            return cause;
        }
        String detail = cause.getMessage() == null ? "" : cause.getMessage()
            .replace("已恢复原配置", "").replace("已改回原状态", "").trim();
        return new BizException(500, action + "结果未确认，请检查目标主机配置及 nginx 状态"
            + (detail.isEmpty() ? "" : "：" + detail));
    }

    /**
     * 统一写法：备份 → 写入 → nginx -t → 失败回滚。 */
    private void writeConfig(Host h, String operator, WebsiteModels.State st,
                             WebsiteConfig.Spec spec, String content,
                             String kind, String path, boolean creating) {
        String b64 = b64(content);
        StringBuilder cmd = new StringBuilder("set -eu\n");
        cmd.append("path=").append(ManagedArgs.quote(path)).append("\n")
            .append("exec 9>/etc/nginx/conf.d/.opsmind-site-write.lock; flock -x 9\n")
            .append("[ ! -L \"$path\" ] || exit 1\n")
            .append(creating ? "[ ! -e \"$path\" ] || exit 1\n" : "[ -f \"$path\" ] || exit 1\n")
            .append("work=$(mktemp -d \"$path.write.XXXXXXXX\")\n")
            .append("trap 'rm -f -- \"$work/new\" \"$work/old\" \"$work/error\"; rmdir -- \"$work\" 2>/dev/null || true' EXIT\n");
        cmd.append(baselineTest(st)).append('\n');
        if ("static".equals(spec.type()) && !spec.rootPath().isEmpty()) {
            String root = ManagedArgs.quote(spec.rootPath());
            cmd.append("if [ ! -d ").append(root).append(" ]; then mkdir -p ").append(root).append("; fi\n");
            cmd.append("if [ -z \"$(ls -A ").append(root).append(" 2>/dev/null)\" ]; then\n");
            cmd.append("  printf '%s\\n' '<!doctype html>' '<title>站点已就绪</title>'")
                .append(" '<h1>站点已就绪</h1><p>这个目录由智维平台的网站功能创建，替换 index.html 即可上线。</p>'")
                .append(" > ").append(root).append("/index.html\n");
            cmd.append("fi\n");
        }
        cmd.append("old=0; if [ -f \"$path\" ]; then cp -p -- \"$path\" \"$work/old\"; cp -p -- \"$path\" \"$work/new\"; old=1; fi\n");
        cmd.append("expected=").append(ManagedArgs.quote(b64)).append("\nprintf '%s' \"$expected\" | base64 -d > \"$work/new\"\n");
        cmd.append("actual=$(base64 -w0 \"$work/new\"); [ \"$actual\" = \"$expected\" ] || exit 1\n");
        cmd.append("if [ \"$old\" = 0 ]; then chmod 644 \"$work/new\"; fi; mv -f -- \"$work/new\" \"$path\"\n");
        cmd.append("if ! ").append(testCmd(st)).append(" >\"$work/error\" 2>&1; then\n");
        cmd.append("  cat \"$work/error\" >&2; if [ \"$old\" = 1 ]; then mv -f -- \"$work/old\" \"$path\" || ")
            .append("{ trap - EXIT; echo \"恢复失败，原配置保存在 $work/old\" >&2; exit 1; }; else rm -f -- \"$path\"; fi\n")
            .append("  exit 1\nfi\necho '@@OK'");

        String out;
        try {
            out = exec.write(h.getId(), operator, kind, ManagedSource.WEBSITE, cmd.toString(), 120);
        } catch (BizException e) {
            throw remoteOutcomeUnknown("写入站点", e);
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "写入后未确认 nginx 配置状态，请手动执行 nginx -t 检查 " + path);
        }
    }

    /** 写前基线：主机上原本就有坏配置时，先说清楚不是我们写的。 */
    private static String baselineTest(WebsiteModels.State st) {
        return "err=$(" + testCmd(st) + " 2>&1 >/dev/null) || {"
            + " echo '这台主机现有的 nginx 配置本来就不合法，未做任何修改：' >&2;"
            + " printf '%s\\n' \"$err\" >&2; exit 1; }";
    }

    /**
     * nginx 校验命令。
     *
     * <p>主机上用发行版包装的 nginx 直接执行；应用商店装的是容器，宿主机上没有
     * nginx 可执行文件，只能进容器执行 —— 两者读的是同一份 {@code /etc/nginx/conf.d}。
     */
    private static String testCmd(WebsiteModels.State st) {
        return st.nginxContainer().isEmpty()
            ? "nginx -t"
            : "docker exec " + ManagedArgs.quote(st.nginxContainer()) + " nginx -t";
    }

    /** 重载命令：主机走 systemd，容器走 {@code nginx -s reload}。 */
    private static String reloadCmd(WebsiteModels.State st) {
        return st.nginxContainer().isEmpty()
            ? "systemctl reload nginx 2>/dev/null || nginx -s reload 2>/dev/null"
            : "docker exec " + ManagedArgs.quote(st.nginxContainer()) + " nginx -s reload 2>/dev/null";
    }

    private static String b64(String content) {
        return Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
    }

    private static void requireNginx(WebsiteModels.State st) {
        if (!st.nginxInstalled()) {
            throw new BizException(400,
                "未检测到 Nginx，请先在主机上安装 Nginx");
        }
        if (!st.configDirPresent()) {
            throw new BizException(400,
                "这台主机上不存在 /etc/nginx/conf.d。nginx 可能不是用发行版包安装的，"
                    + "平台不会去猜配置目录，请改用发行版包安装或手工维护");
        }
    }

    /** 归一化表单：静态站要根目录，反代要上游；两种都校验端口。包内可见以便单测直接验参数。 */
    static WebsiteConfig.Spec specOf(WebsiteModels.Form form) {
        if (form == null) {
            throw new BizException(400, "缺少站点参数");
        }
        String name = ManagedArgs.name(form.name(), "站点名");
        List<String> domains = WebsiteConfig.domains(form.domains());
        String type = WebsiteConfig.siteType(form.type());
        int port = ManagedArgs.port(form.port(), "监听端口");
        String rootPath = "";
        String upstream = "";
        if ("static".equals(type)) {
            rootPath = WebsiteConfig.siteRoot(form.rootPath());
        } else {
            upstream = WebsiteConfig.upstream(form.upstream());
        }
        return new WebsiteConfig.Spec(name, domains, type, rootPath, upstream, port, false);
    }

    /** 包内可见：单测直接喂探测输出验证解析。 */
    WebsiteModels.State parseState(Host h, String raw) {
        String bin = section(raw, "@@NGINX_BIN", "@@NGINX_VER").trim();
        String ver = section(raw, "@@NGINX_VER", "@@NGINX_CTR").trim();
        String ctr = section(raw, "@@NGINX_CTR", "@@NGINX_CTR_RUN").trim();
        String ctrRun = section(raw, "@@NGINX_CTR_RUN", "@@NGINX_CTR_VER").trim();
        String ctrVer = section(raw, "@@NGINX_CTR_VER", "@@NGINX_CTR_MOUNTS").trim();
        String ctrMounts = section(raw, "@@NGINX_CTR_MOUNTS", "@@NGINX_ACTIVE");
        String active = section(raw, "@@NGINX_ACTIVE", "@@CONF_DIR").trim();
        String confDir = section(raw, "@@CONF_DIR", "@@FILES").trim();
        String files = section(raw, "@@FILES", null);
        // 容器版只认「把宿主 conf.d 挂进来」的那种：平台写宿主文件，容器才看得到
        boolean byContainer = bin.isEmpty() && !ctr.isEmpty()
            && ctrMounts.contains("|" + WebsiteConfig.CONF_DIR + "|");

        Map<String, String> contents = new LinkedHashMap<>();
        String current = null;
        StringBuilder buf = new StringBuilder();
        for (String line : files.split("\n")) {
            if (line.startsWith("@@FILE ")) {
                if (current != null) {
                    contents.put(current, buf.toString());
                }
                current = line.substring("@@FILE ".length()).trim();
                buf = new StringBuilder();
            } else if (current != null) {
                buf.append(line).append('\n');
            }
        }
        if (current != null) {
            contents.put(current, buf.toString());
        }

        Map<String, WebsiteModels.Site> byName = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : contents.entrySet()) {
            String fileName = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
            boolean disabled = fileName.endsWith(".disabled");
            String base = disabled ? fileName.substring(0, fileName.length() - ".disabled".length()) : fileName;
            if (!base.startsWith(WebsiteConfig.FILE_PREFIX) || !base.endsWith(".conf")) {
                continue;
            }
            String name = base.substring(WebsiteConfig.FILE_PREFIX.length(),
                base.length() - ".conf".length());
            if (name.isEmpty()) {
                continue;
            }
            WebsiteConfig.Parsed p = WebsiteConfig.parse(name, e.getValue(), !disabled);
            byName.put(name, new WebsiteModels.Site(name, p.domains(), p.type(), p.rootPath(),
                p.upstream(), p.port(), p.ssl(), p.enabled(), true));
        }

        boolean installed = !bin.isEmpty() || byContainer;
        boolean running = byContainer ? !ctrRun.isEmpty() : "active".equals(active);
        String note = "";
        if (!installed) {
            note = "未检测到 Nginx，网站功能不可用；请先在主机上安装 Nginx";
        } else if (!running) {
            note = byContainer
                ? "Nginx 容器 " + ctr + " 未运行。配置更改将在容器启动后生效"
                : "Nginx 已安装但未运行（systemctl 状态：" + (active.isEmpty() ? "未知" : active)
                    + "）。配置更改将在服务启动后生效";
        }
        return new WebsiteModels.State(h.getId(), h.getName(), installed, running,
            bin.isEmpty() ? ctrVer : ver, byContainer ? ctr : "", "yes".equals(confDir),
            new ArrayList<>(byName.values()), note);
    }

    /** 日志段按 @@LOG 路径切分；access / error 各一份。 */
    private static Map<String, List<String>> splitLogs(String raw) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        String current = null;
        List<String> lines = new ArrayList<>();
        for (String line : raw.split("\n")) {
            if (line.startsWith("@@LOG ")) {
                if (current != null) {
                    out.put(current, lines);
                }
                String path = line.substring("@@LOG ".length()).trim().toLowerCase(Locale.ROOT);
                current = path.endsWith(".error.log") ? "error"
                    : path.endsWith(".access.log") ? "access" : path;
                lines = new ArrayList<>();
            } else if (current != null) {
                lines.add(line);
            }
        }
        if (current != null) {
            out.put(current, lines);
        }
        return out;
    }

    private static String section(String raw, String start, String end) {
        int from = raw.indexOf(start);
        if (from < 0) {
            return "";
        }
        from += start.length();
        int to = end == null ? raw.length() : raw.indexOf(end, from);
        if (to < 0) {
            to = raw.length();
        }
        return raw.substring(from, to);
    }
}
