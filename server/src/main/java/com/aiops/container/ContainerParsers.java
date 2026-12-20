package com.aiops.container;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * docker 命令输出的解析。全部是静态方法，单测可以直接喂字符串，
 * 不依赖 SSH，也不依赖目标机上真的有 docker。
 *
 * <p>输出格式固定用 {@code |} 作分隔符：docker 的这些字段（名称、镜像、端口）
 * 里不会出现竖线，比制表符更容易在日志里肉眼辨认。
 */
public final class ContainerParsers {

    public static final String MARK_PS = "@@PS";
    public static final String MARK_IMG = "@@IMG";
    public static final String MARK_VER = "@@VER";

    /** 容器 ID 只接受十六进制，日志接口要用它拼命令行，必须先卡死。 */
    private static final Pattern CONTAINER_ID = Pattern.compile("^[0-9a-fA-F]{6,64}$");

    private ContainerParsers() {}

    /** 一条复合命令的输出按标记切成三段；缺哪段返回空串。 */
    public record Sections(String ps, String images, String version) {
    }

    public static Sections split(String raw) {
        String text = raw == null ? "" : raw;
        int iPs = text.indexOf(MARK_PS);
        int iImg = text.indexOf(MARK_IMG);
        int iVer = text.indexOf(MARK_VER);
        if (iPs < 0) {
            return new Sections(text, "", "");
        }
        int psEnd = iImg > iPs ? iImg : (iVer > iPs ? iVer : text.length());
        String ps = text.substring(iPs + MARK_PS.length(), psEnd);

        String images = "";
        if (iImg >= 0) {
            int imgEnd = iVer > iImg ? iVer : text.length();
            images = text.substring(iImg + MARK_IMG.length(), imgEnd);
        }

        String version = iVer >= 0 ? text.substring(iVer + MARK_VER.length()) : "";
        return new Sections(ps, images, version);
    }

    /** 取两个标记之间的文本；任一标记缺失就返回空串。 */
    public static String between(String raw, String start, String end) {
        String text = raw == null ? "" : raw;
        int i = text.indexOf(start);
        if (i < 0) {
            return "";
        }
        int from = i + start.length();
        int to = text.indexOf(end, from);
        return text.substring(from, to < 0 ? text.length() : to);
    }

    /** 解析一条命令输出里的整数计数（如 {@code wc -l}），解析不了按 0。 */
    public static int count(String section) {
        String t = section == null ? "" : section.trim();
        try {
            return Integer.parseInt(t.lines().findFirst().orElse("0").trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static List<ContainerModels.ContainerItem> containers(String section) {
        List<ContainerModels.ContainerItem> out = new ArrayList<>();
        for (String line : lines(section)) {
            // docker ps --format '{{json .}}' 每行一个 JSON 对象；报错文本不是 JSON，跳过。
            if (!line.startsWith("{")) {
                continue;
            }
            String id = jsonField(line, "ID");
            if (id.isEmpty()) {
                continue;
            }
            out.add(new ContainerModels.ContainerItem(
                id, jsonField(line, "Names"), jsonField(line, "Image"),
                jsonField(line, "State"), jsonField(line, "Status"), jsonField(line, "Ports")));
        }
        return out;
    }

    /**
     * 从一行 JSON 里取一个字符串字段。
     *
     * <p>不引 Jackson：这个解析器要保持零依赖，方便单测直接跑。docker 的这些字段
     * 不会出现嵌套结构，按转义规则手工扫描已经足够，遇到未知转义按原样保留。
     */
    static String jsonField(String json, String key) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) {
            return "";
        }
        int j = i + needle.length();
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) {
            j++;
        }
        if (j >= json.length() || json.charAt(j) != '"') {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int k = j + 1; k < json.length(); k++) {
            char c = json.charAt(k);
            if (c == '"') {
                break;
            }
            if (c != '\\' || k + 1 >= json.length()) {
                sb.append(c);
                continue;
            }
            char n = json.charAt(++k);
            switch (n) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case 'u' -> {
                    if (k + 4 < json.length()) {
                        sb.append((char) Integer.parseInt(json.substring(k + 1, k + 5), 16));
                        k += 4;
                    }
                }
                default -> sb.append(n);
            }
        }
        return sb.toString();
    }

    /**
     * 解析 {@code docker compose ls --format json} 的输出。
     *
     * <p>该命令**不支持 Go 模板**（只认 {@code table} / {@code json}），
     * 所以必须按 JSON 数组解析。ConfigFiles 是逗号分隔的路径串。
     * 命令出错时这一段是报错文本而不是 JSON，直接跳过。
     */
    public static List<ContainerModels.ComposeItem> composeProjects(String section) {
        List<ContainerModels.ComposeItem> out = new ArrayList<>();
        String text = section == null ? "" : section.trim();
        int i = text.indexOf('[');
        if (i < 0) {
            return out;
        }
        for (String obj : jsonObjects(text.substring(i))) {
            String name = jsonField(obj, "Name");
            if (name.isEmpty()) {
                continue;
            }
            out.add(new ContainerModels.ComposeItem(
                name, jsonField(obj, "Status"), jsonField(obj, "ConfigFiles")));
        }
        return out;
    }

    /** 把一个 JSON 数组文本拆成若干顶层对象文本（按大括号深度切，跳过字符串内的括号）。 */
    static List<String> jsonObjects(String arrayText) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = -1;
        boolean inString = false;
        for (int i = 0; i < arrayText.length(); i++) {
            char c = arrayText.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.add(arrayText.substring(start, i + 1));
                    start = -1;
                }
            }
        }
        return out;
    }

    public static List<ContainerModels.ImageItem> images(String section) {
        List<ContainerModels.ImageItem> out = new ArrayList<>();
        for (String line : lines(section)) {
            String[] p = line.split("\\|", 5);
            if (p.length < 5) {
                continue;
            }
            out.add(new ContainerModels.ImageItem(
                p[0].trim(), p[1].trim(), p[2].trim(), p[3].trim(), p[4].trim()));
        }
        return out;
    }

    /** docker 版本行可能带换行或 "*" 之类的杂字符，只留第一行。 */
    public static String version(String section) {
        for (String line : lines(section)) {
            String v = line.trim();
            if (!v.isEmpty() && !v.contains(" ") && !v.contains("|")) {
                return v;
            }
        }
        return "";
    }

    /**
     * 目标机上 docker 不可用时的原因；可用时返回 null。
     *
     * <p>判断依据是命令本身的报错文本，而不是退出码：复合命令里
     * {@code echo} 始终成功，整体退出码不可靠。
     */
    public static String unavailableReason(String psSection, String imagesSection) {
        String blob = (psSection == null ? "" : psSection) + "\n" + (imagesSection == null ? "" : imagesSection);
        String lower = blob.toLowerCase();
        if (lower.contains("command not found") || lower.contains("docker: not found")) {
            return "目标主机上没有安装 docker";
        }
        if (lower.contains("cannot connect to the docker daemon")
            || lower.contains("is the docker daemon running")) {
            return "docker 守护进程没有运行";
        }
        if (lower.contains("permission denied") && lower.contains("docker")) {
            return "当前 SSH 账号没有访问 docker 的权限（需要加入 docker 组或使用 root）";
        }
        return null;
    }

    public static boolean isValidContainerId(String id) {
        return id != null && CONTAINER_ID.matcher(id.trim()).matches();
    }

    private static List<String> lines(String section) {
        List<String> out = new ArrayList<>();
        if (section == null) {
            return out;
        }
        for (String line : section.split("\n")) {
            String t = line.strip();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }
}
