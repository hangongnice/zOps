package com.aiops.managed.appstore;

import com.aiops.common.BizException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 把 {@link AppCatalog.App} 与用户填的参数拼成一份 docker-compose.yml。
 *
 * <h3>为什么单独一个类，且要能被单测直接跑</h3>
 * <p>compose 文件是**写进目标机磁盘并会被 docker 解析**的东西，拼错一个引号就是
 * 一条注入路径。这里把拼装与 SSH 完全解耦，单测可以对着每个内置应用跑一遍，
 * 确认生成的文件在结构上永远成立。
 *
 * <h3>注入面怎么封住</h3>
 * <ul>
 *   <li>应用 key、镜像、容器端口、容器内路径**全部来自内置目录**，不接受用户输入；</li>
 *   <li>用户只能填宿主机端口与环境变量的值。端口校验成 1~65535 的整数；
 *       环境变量的键必须命中目录里声明过的键；值做 YAML 字符串转义并拒绝换行。</li>
 * </ul>
 * 这样即使有人在端口框里写 {@code 80; rm -rf /}，也在第一步就被拒。
 */
public final class ComposeTemplate {

    private ComposeTemplate() {}

    /** 应用目录的父目录。卸载时只删这里面的、带 {@code aiops-managed} 标记的子目录。 */
    public static final String APP_ROOT = "/opt/aiops-apps";

    /** 环境变量值的上限：够放连接串与口令，又不会把 compose 撑成一个文件传输通道。 */
    static final int MAX_VALUE_LENGTH = 512;

    /** 换行会把 YAML 的一行拆成两行，等于让人往文件里注入键。 */
    private static final Pattern NEWLINE = Pattern.compile("[\\r\\n]");

    /** 合法应用名：小写字母、数字、短横线，首字符必须是字母或数字。 */
    private static final Pattern APP_KEY = Pattern.compile("^[a-z0-9][a-z0-9-]{0,31}$");

    /** 生成的 compose 文件全文。tag 来自目录里登记的可用版本，不接受任意输入。 */
    public static String render(AppCatalog.App app, String tag, int hostPort,
                                Map<String, String> env) {
        return render(app, tag, hostPort, env, AppAdvanced.defaults());
    }

    /**
     * 带「高级设置」的版本。
     *
     * <p>高级项全部经过 {@link AppAdvanced} 收敛：容器名按白名单正则校验，
     * CPU/内存有上限，重启策略只能取 Docker 认的四种值。
     * 端口对外可见性采用最小暴露原则：默认只绑 127.0.0.1，显式勾选后才绑 0.0.0.0。
     */
    public static String render(AppCatalog.App app, String tag, int hostPort,
                                Map<String, String> env, AppAdvanced advanced) {
        if (!APP_KEY.matcher(app.key()).matches()) {
            throw new BizException(500, "应用标识不合法：" + app.key());
        }
        if (hostPort < 1 || hostPort > 65535) {
            throw new BizException(400, "端口必须在 1~65535 之间");
        }
        // tag 必须是目录里登记过的，否则就是「用户可以指定任意镜像」
        AppCatalog.Version version = AppCatalog.findVersion(app.key(), tag);
        if (version == null) {
            throw new BizException(400, "应用 " + app.name() + " 没有版本 " + tag);
        }
        AppAdvanced adv = advanced == null ? AppAdvanced.defaults() : advanced;
        if (!adv.hasValidName()) {
            throw new BizException(400, "容器名只能包含字母、数字、下划线与短横线，且不能以符号开头");
        }
        if (adv.cpuLimit() < 0 || adv.cpuLimit() > AppAdvanced.MAX_CPU) {
            throw new BizException(400, "CPU 上限必须在 0~" + (int) AppAdvanced.MAX_CPU + " 核之间");
        }
        if (adv.memoryLimit() < 0
            || adv.memoryLimit() * ("G".equals(adv.resolvedUnit()) ? 1024 : 1) > AppAdvanced.MAX_MEMORY_MB) {
            throw new BizException(400, "内存上限不能超过 256 GB");
        }
        String policy = adv.restartPolicy() == null || adv.restartPolicy().isBlank()
            ? "unless-stopped" : adv.restartPolicy();
        if (!AppAdvanced.POLICIES.contains(policy)) {
            throw new BizException(400, "不支持的重启策略：" + policy);
        }

        Map<String, String> resolved = resolveEnv(app, env);
        String image = AppCatalog.imageOf(app, version.tag());

        List<String> out = new ArrayList<>();
        out.add("# 由平台生成，不要手工改：卸载时会被覆盖，选择删除数据时整个目录会被删除。");
        out.add("# aiops-managed app=" + app.key() + " version=" + version.tag());
        out.add("services:");
        out.add("  " + app.key() + ":");
        out.add("    image: " + image);
        out.add("    container_name: " + yamlString(adv.resolvedName(app.key())));
        out.add("    restart: " + policy);

        if (app.command() != null && !app.command().isBlank()) {
            // 命令本身来自内置目录，仍按 YAML 块标量包一层，避免里面有冒号被误读。
            out.add("    command: " + yamlString(app.command()));
        }

        // 端口默认只绑回环：没勾「端口外部访问」时，服务只能从主机内部访问。
        // 采用最小暴露默认策略，避免装完就把数据库等服务直接暴露到公网。
        String bindHost = adv.allowPort() ? "" : "127.0.0.1:";
        out.add("    ports:");
        out.add("      - " + yamlString(bindHost + hostPort + ":" + app.containerPort()));

        if (!resolved.isEmpty()) {
            out.add("    environment:");
            for (Map.Entry<String, String> e : resolved.entrySet()) {
                out.add("      " + e.getKey() + ": " + yamlString(e.getValue().replace("$", "$$")));
            }
        }

        boolean namedData = AppCatalog.NAMED_DATA.contains(app.key());
        List<String> extraMounts = AppCatalog.EXTRA_MOUNTS.getOrDefault(app.key(), List.of());
        if (app.dataPath() != null || !extraMounts.isEmpty()) {
            out.add("    volumes:");
            if (app.dataPath() != null) {
                out.add("      - " + yamlString((namedData ? "zops_data:" : "./data:") + app.dataPath()));
            }
            // 宿主路径来自内置目录（不接受用户输入），宿主与容器同路径，便于平台按主机路径读写
            for (String path : extraMounts) {
                out.add("      - " + yamlString(path + ":" + path));
            }
        }

        // 资源上限用 deploy.resources.limits，与 compose v3 的标准写法一致。
        // 两个都是 0 时不写这一段：空限制会让部分老版本 compose 报错。
        String cpus = adv.cpusSpec();
        String memory = adv.memorySpec();
        if (cpus != null || memory != null) {
            out.add("    deploy:");
            out.add("      resources:");
            out.add("        limits:");
            if (cpus != null) {
                out.add("          cpus: " + yamlString(cpus));
            }
            if (memory != null) {
                out.add("          memory: " + yamlString(memory));
            }
        }

        if (namedData) {
            out.add("volumes:");
            out.add("  zops_data: {}");
        }
        if (app.note() != null) {
            out.add("# 注意：" + NEWLINE.matcher(app.note()).replaceAll(" "));
        }
        return String.join("\n", out) + "\n";
    }

    /**
     * 把用户填的环境变量与目录里声明的字段对起来。
     *
     * <p>规则：目录里声明 required 的键必须有值；用户多传的键直接拒绝（不静默丢弃，
     * 否则填错一个字母会以为生效了）。
     */
    static Map<String, String> resolveEnv(AppCatalog.App app, Map<String, String> submitted) {
        Map<String, String> given = submitted == null ? Map.of() : submitted;
        Map<String, String> declared = new LinkedHashMap<>();
        for (AppCatalog.EnvField f : app.envFields()) {
            declared.put(f.key(), "");
        }

        for (String key : given.keySet()) {
            if (!declared.containsKey(key)) {
                throw new BizException(400, "应用 " + app.name() + " 不接受环境变量 " + key);
            }
        }

        Map<String, String> out = new LinkedHashMap<>();
        for (AppCatalog.EnvField f : app.envFields()) {
            String raw = given.get(f.key());
            String value = raw == null || raw.isBlank() ? f.defaultVal() : raw.trim();
            if (value == null || value.isEmpty()) {
                if (f.required()) {
                    throw new BizException(400, "「" + f.label() + "」不能为空");
                }
                continue;
            }
            if (value.length() > MAX_VALUE_LENGTH) {
                throw new BizException(400,
                    "「" + f.label() + "」太长，最多 " + MAX_VALUE_LENGTH + " 个字符");
            }
            if (NEWLINE.matcher(value).find()) {
                throw new BizException(400, "「" + f.label() + "」不能包含换行");
            }
            out.put(f.key(), value);
        }
        if ("meilisearch".equals(app.key()) && out.get("MEILI_MASTER_KEY").length() < 16) {
            throw new BizException(400, "Meilisearch 主密钥至少需要 16 个字符");
        }
        return out;
    }

    /**
     * 把任意文本包成 YAML 的单引号字符串。
     *
     * <p>单引号标量里唯一的特殊字符就是单引号本身，连写两个即可转义。
     * 这样冒号、井号、花括号、反斜杠都不会被 YAML 当成结构字符。
     */
    static String yamlString(String raw) {
        String s = raw == null ? "" : raw;
        return "'" + s.replace("'", "''") + "'";
    }

    /** 应用目录：{@code /opt/aiops-apps/<key>}。 */
    public static String dirOf(String appKey) {
        return APP_ROOT + "/" + appKey;
    }

    /** compose 文件路径。 */
    public static String composeFileOf(String appKey) {
        return dirOf(appKey) + "/docker-compose.yml";
    }
}
