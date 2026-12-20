package com.aiops.managed.website;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Nginx 站点配置的生成、校验与解析。
 *
 * <p>本类只做纯字符串运算，不连主机、不碰数据库，方便单测把「生成出来的配置到底长什么样」
 * 逐行钉住 —— nginx 配置写错一台机器，上面的站点会一起挂掉，这是本模块唯一不能出错的地方。
 *
 * <h3>为什么只写 conf.d 里的单文件</h3>
 * <p>平台只碰 {@code /etc/nginx/conf.d/aiops-{name}.conf}，绝不改 {@code nginx.conf}。
 * 每个站点独占一个文件、每个文件第一行都带 {@code aiops-managed} 标记：
 * 出问题删掉这一个文件即可恢复，不会牵连主机上既有的站点。
 *
 * <h3>上游地址为什么比「IPv4 或域名」更严</h3>
 * <p>反向代理是平台替服务器写下的一条出站连接。如果允许填任意域名，
 * 平台就没法证明它指向内网：域名可以随时被改指公网（DNS rebinding），
 * 于是「防 SSRF」就只剩一句注释。所以这里只放行两类上游：
 * <ul>
 *   <li>私有 / 回环 IPv4：{@code 127.0.0.0/8}、{@code 10/8}、{@code 172.16/12}、{@code 192.168/16}</li>
 *   <li>内网主机名：单段名字（{@code redis}、{@code localhost}）或以
 *       {@code .local} / {@code .internal} / {@code .lan} / {@code .localdomain} 结尾的名字</li>
 * </ul>
 * 公网 IP 与带公网后缀的域名（{@code example.com}）一律拒绝，错误信息里直接告诉用户改填内网 IP。
 */
public final class WebsiteConfig {

    private WebsiteConfig() {}

    /** 平台站点配置目录。 */
    public static final String CONF_DIR = "/etc/nginx/conf.d";
    /** 平台站点文件名前缀。删除与改写的唯一依据。 */
    public static final String FILE_PREFIX = "aiops-";
    /** 自签证书目录。 */
    public static final String SSL_DIR = "/etc/nginx/ssl";

    /** 站点根目录禁止落在这些目录及它们的子目录里。 */
    private static final List<String> FORBIDDEN_ROOTS =
        List.of("/etc", "/boot", "/dev", "/proc", "/sys", "/root", "/var/lib", "/var/log",
            "/run", "/home", "/opt/aiops-apps", "/opt/opsmind-publish");

    /** 允许的内网域名后缀（单段名另外单独判断）。 */
    private static final List<String> PRIVATE_SUFFIXES =
        List.of(".local", ".internal", ".lan", ".localdomain", ".home.arpa");

    private static final int MAX_DOMAINS = 10;

    public static String fileName(String name) {
        return FILE_PREFIX + name + ".conf";
    }

    public static String configPath(String name) {
        return CONF_DIR + "/" + fileName(name);
    }

    public static String disabledPath(String name) {
        return configPath(name) + ".disabled";
    }

    public static String sslDir(String name) {
        return SSL_DIR + "/" + FILE_PREFIX + name;
    }

    /**
     * 解析逗号分隔的域名列表。逐个过 {@link ManagedArgs#domain}，去重、保序、限个数。
     */
    public static List<String> domains(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            throw new BizException(400, "至少填一个域名");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : text.split("[,，\\s]+")) {
            String d = part.trim();
            if (d.isEmpty()) {
                continue;
            }
            out.add(ManagedArgs.domain(d));
        }
        if (out.isEmpty()) {
            throw new BizException(400, "至少填一个域名");
        }
        if (out.size() > MAX_DOMAINS) {
            throw new BizException(400, "一个站点最多 " + MAX_DOMAINS + " 个域名");
        }
        return new ArrayList<>(out);
    }

    /** 站点根目录：绝对路径 + 越权目录检查。 */
    public static String siteRoot(String raw) {
        String p = ManagedArgs.absPath(raw, "站点根目录");
        if (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if ("/".equals(p)) {
            throw new BizException(400, "站点根目录不能是整个根目录 /");
        }
        for (String forbidden : FORBIDDEN_ROOTS) {
            if (p.equals(forbidden) || p.startsWith(forbidden + "/")) {
                throw new BizException(400,
                    "站点根目录不能是 " + forbidden + " 或它的子目录（会把系统配置暴露成网站内容）");
            }
        }
        return p;
    }

    /**
     * 反向代理上游：{@code host:port}，host 只能是私有 / 回环 IPv4 或内网主机名。
     */
    public static String upstream(String raw) {
        String v = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty()) {
            throw new BizException(400, "反向代理要填上游地址，格式 host:port，例如 127.0.0.1:8080");
        }
        if (v.contains("/") || v.contains("://") || v.contains("@") || v.contains(" ")
            || v.contains("\\") || v.contains(";")) {
            throw new BizException(400, "上游地址只能写 host:port，不要带协议、路径或参数");
        }
        int idx = v.lastIndexOf(':');
        if (idx <= 0 || idx != v.indexOf(':')) {
            throw new BizException(400, "上游地址格式是 host:port，例如 127.0.0.1:8080（IPv6 暂不支持）");
        }
        String host = v.substring(0, idx);
        String portText = v.substring(idx + 1);
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new BizException(400, "上游端口必须是数字");
        }
        ManagedArgs.port(port, "上游端口");

        if (host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            if (!isPrivateIpv4(host)) {
                throw new BizException(400,
                    "上游只能是内网或本机地址（127.x / 10.x / 172.16-31.x / 192.168.x），不能是公网 IP");
            }
            return host + ":" + port;
        }
        if (isInternalHostname(host)) {
            return host + ":" + port;
        }
        throw new BizException(400,
            "上游主机名只能是本机或内网名字（localhost、单段名字、*.local / *.internal / *.lan）。"
                + "公网域名无法保证指向内网，请改填目标机的内网 IP");
    }

    static boolean isPrivateIpv4(String host) {
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            n[i] = Integer.parseInt(parts[i]);
            if (n[i] > 255) {
                return false;
            }
        }
        if (n[0] == 127) {
            return true;
        }
        if (n[0] == 10) {
            return true;
        }
        if (n[0] == 172 && n[1] >= 16 && n[1] <= 31) {
            return true;
        }
        return n[0] == 192 && n[1] == 168;
    }

    static boolean isInternalHostname(String host) {
        if (host.isEmpty() || host.length() > 253) {
            return false;
        }
        if (!host.matches("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$")) {
            return false;
        }
        if (!host.contains(".")) {
            // 单段名字走 /etc/hosts 或 docker 网络，不会解析到公网
            return true;
        }
        for (String suffix : PRIVATE_SUFFIXES) {
            if (host.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /** 站点类型归一化。 */
    public static String siteType(String raw) {
        return ManagedArgs.oneOf(raw, "站点类型", "static", "proxy");
    }

    /** 生成一份完整的 nginx server 配置。 */
    public static String build(Spec spec) {
        List<String> lines = new ArrayList<>();
        lines.add("# " + com.aiops.managed.ManagedExecutor.MARKER
            + " —— 本文件由智维平台生成，保存站点时整份重写；手工修改的内容会在下次保存时丢失");
        lines.add("server {");
        lines.add("    listen " + spec.port() + (spec.ssl() ? " ssl" : "") + ";");
        lines.add("    server_name " + String.join(" ", spec.domains()) + ";");
        lines.add("");
        lines.add("    access_log /var/log/nginx/" + FILE_PREFIX + spec.name() + ".access.log;");
        lines.add("    error_log  /var/log/nginx/" + FILE_PREFIX + spec.name() + ".error.log;");
        if (spec.ssl()) {
            lines.add("");
            lines.add("    ssl_certificate     " + sslDir(spec.name()) + "/cert.pem;");
            lines.add("    ssl_certificate_key " + sslDir(spec.name()) + "/key.pem;");
            lines.add("    ssl_protocols TLSv1.2 TLSv1.3;");
            lines.add("    ssl_session_cache shared:aiops_" + spec.name() + ":10m;");
        }
        lines.add("");
        if ("proxy".equals(spec.type())) {
            lines.add("    location / {");
            lines.add("        proxy_pass http://" + spec.upstream() + ";");
            lines.add("        proxy_http_version 1.1;");
            lines.add("        proxy_set_header Host $host;");
            lines.add("        proxy_set_header X-Real-IP $remote_addr;");
            lines.add("        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;");
            lines.add("        proxy_set_header X-Forwarded-Proto $scheme;");
            lines.add("    }");
        } else {
            lines.add("    root  " + spec.rootPath() + ";");
            lines.add("    index index.html index.htm;");
            lines.add("");
            lines.add("    location / {");
            lines.add("        try_files $uri $uri/ =404;");
            lines.add("    }");
        }
        lines.add("}");
        return String.join("\n", lines) + "\n";
    }

    /** 生成配置所需的全部字段，均已通过本类校验。 */
    public record Spec(String name, List<String> domains, String type, String rootPath,
                       String upstream, int port, boolean ssl) {
    }

    /**
     * 从配置原文解析出站点信息。
     *
     * <p>只用于展示：解析失败（文件被手工改成了别的结构）时各字段留空，
     * 名称与启停状态仍然以文件本身为准，不会因为解析不出来就把站点当作不存在。
     */
    public static Parsed parse(String name, String content, boolean enabled) {
        List<String> domains = new ArrayList<>();
        String rootPath = "";
        String upstream = "";
        String type = "static";
        int port = 80;
        boolean ssl = false;
        for (String rawLine : (content == null ? "" : content).split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("server_name ")) {
                String rest = line.substring("server_name ".length()).replace(";", "").trim();
                for (String d : rest.split("\\s+")) {
                    if (!d.isEmpty()) {
                        domains.add(d.toLowerCase(Locale.ROOT));
                    }
                }
            } else if (line.startsWith("listen ")) {
                String rest = line.substring("listen ".length()).replace(";", "").trim();
                String[] parts = rest.split("\\s+");
                if (parts.length > 0) {
                    try {
                        port = Integer.parseInt(parts[0]);
                    } catch (NumberFormatException ignored) {
                        // 保留默认端口
                    }
                }
                for (String p : parts) {
                    if ("ssl".equalsIgnoreCase(p)) {
                        ssl = true;
                    }
                }
            } else if (line.startsWith("root ")) {
                rootPath = line.substring("root ".length()).replace(";", "").trim();
            } else if (line.startsWith("proxy_pass ")) {
                String v = line.substring("proxy_pass ".length()).replace(";", "").trim();
                type = "proxy";
                upstream = stripScheme(v);
            } else if (line.startsWith("ssl_certificate ")) {
                ssl = true;
            }
        }
        return new Parsed(name, domains, type, rootPath, upstream, port, ssl, enabled);
    }

    private static String stripScheme(String v) {
        int i = v.indexOf("://");
        String rest = i > 0 ? v.substring(i + 3) : v;
        return rest.endsWith("/") ? rest.substring(0, rest.length() - 1) : rest;
    }

    /** 解析结果，与 {@code WebsiteModels.Site} 一一对应。 */
    public record Parsed(String name, List<String> domains, String type, String rootPath,
                         String upstream, int port, boolean ssl, boolean enabled) {
    }
}
