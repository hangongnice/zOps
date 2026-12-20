package com.aiops.hostlog;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 主机日志文本 → 结构化行。
 *
 * <p>{@link HostLogService} 拿到的是一段纯文本（journalctl 或 /var/log 的 tail 结果），
 * 直接塞进一个 {@code <pre>} 只能「看」，没法按级别筛、按服务筛，也点不出详情。
 * 这里把它拆成「时间 / 优先级 / 服务 / 消息 / 原文」五段 —— 与日志审计页
 * 主机日志表格的列一一对应。
 *
 * <p>支持三种输入，按出现顺序自动识别：
 * <ol>
 *   <li>journalctl {@code -o short-iso}：{@code 2026-11-13T18:09:42+0800 host svc[pid]: msg}</li>
 *   <li>syslog / auth.log 传统格式：{@code Nov 13 18:09:42 host svc[pid]: msg}</li>
 *   <li>认不出的行：整行进 message，级别记 INFO —— 宁可少标，不要瞎猜。</li>
 * </ol>
 *
 * <p>syslog 的 {@code PRIORITY} 数值（0 紧急 … 7 调试）与界面上的中文标签
 * 在 {@link #priorityLabel(String)} 里统一映射，前端不再各自维护一份。
 */
public final class HostLogParser {

    /** short-iso：2026-11-13T18:09:42+0800 后面可能还有空格分隔的微秒 */
    private static final Pattern ISO = Pattern.compile(
        "^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?)\\s+(.*)$");

    /** 传统 syslog：Nov 13 18:09:42 hostname service[pid]: message */
    private static final Pattern CLASSIC = Pattern.compile(
        "^([A-Z][a-z]{2}\\s+\\d{1,2}\\s+\\d{2}:\\d{2}:\\d{2})\\s+(\\S+)\\s+([^:]+):\\s?(.*)$");

    /** 带方括号优先级的 journalctl 短格式：<4>Nov 13 ... 或 [ERROR] ... */
    private static final Pattern BRACKET_LEVEL = Pattern.compile(
        "^\\s*[<\\[]\\s*(\\d|EMERG|ALERT|CRIT|ERR|ERROR|WARNING|WARN|NOTICE|INFO|DEBUG)\\s*[>\\]]\\s*",
        Pattern.CASE_INSENSITIVE);

    private static final String[] MONTHS = {
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    };

    private HostLogParser() {
    }

    /** 一行解析结果。{@code raw} 保留原文，供详情抽屉原样展示。 */
    public record Line(String time, String priority, String service, String message, String raw) {
    }

    /**
     * @param text  日志原文
     * @param year  传统格式没有年份，用当前年份补；跨年边界可能差一年，属已知取舍
     */
    public static List<Line> parse(String text, int year) {
        List<Line> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        // 续行按批追加，遇到新记录再合并，避免每个栈帧都重建两份全文。
        StringBuilder tail = new StringBuilder();
        Line head = null;
        for (String raw : text.split("\\R")) {
            if (raw.isBlank()) continue;
            Line line = parseOne(raw, year);
            if (line != null) {
                if (head != null) out.add(merge(head, tail));
                head = line;
                tail.setLength(0);
            } else if (head != null) {
                tail.append('\n').append(raw);
            } else {
                out.add(new Line("", "info", "", raw, raw));
            }
        }
        if (head != null) out.add(merge(head, tail));
        return out;
    }

    private static Line merge(Line head, StringBuilder tail) {
        if (tail.isEmpty()) return head;
        String suffix = tail.toString();
        return new Line(head.time(), head.priority(), head.service(), head.message() + suffix, head.raw() + suffix);
    }

    private static Line parseOne(String raw, int year) {
        Matcher iso = ISO.matcher(raw);
        if (iso.matches()) {
            return splitRest(iso.group(1), iso.group(2), raw);
        }
        Matcher classic = CLASSIC.matcher(raw);
        if (classic.matches()) {
            String time = normalizeClassic(classic.group(1), year);
            // 传统格式里第二段是主机名，第三段是 "service[pid]"，第四段才是正文
            String svc = stripPid(classic.group(3).trim());
            String message = classic.group(4);
            return new Line(time, detectLevel(message), svc, message, raw);
        }
        return null;
    }

    /**
     * journalctl 的 short-iso 在时间后面还有 hostname，再往后才是服务与正文。
     * 主机名对使用者没有信息量（他选的就是那台机器），所以丢掉，
     * 但服务名要留下 —— 那是「这条日志是谁写的」。
     */
    private static Line splitRest(String time, String rest, String raw) {
        int sp = rest.indexOf(' ');
        String body = sp > 0 ? rest.substring(sp + 1) : rest;
        String service = "";
        String message = body;
        // 形如 "sshd[1234]: Accepted password ..." 或 "cron[99]: (root) CMD ..."
        Matcher svc = CLASSIC.matcher("Jan 1 00:00:00 x " + body);
        if (svc.matches()) {
            service = stripPid(svc.group(3).trim());
            message = svc.group(4);
        } else {
            int colon = body.indexOf(':');
            if (colon > 0 && colon < 60) {
                service = stripPid(body.substring(0, colon).trim());
                message = body.substring(colon + 1).trim();
            }
        }
        return new Line(time, detectLevel(message), service, message, raw);
    }

    private static String stripPid(String s) {
        int br = s.indexOf('[');
        return br > 0 ? s.substring(0, br) : s;
    }

    private static String normalizeClassic(String time, int year) {
        String[] parts = time.trim().split("\\s+");
        if (parts.length < 3) {
            return time;
        }
        int month = 1;
        for (int i = 0; i < MONTHS.length; i++) {
            if (MONTHS[i].equalsIgnoreCase(parts[0])) {
                month = i + 1;
                break;
            }
        }
        try {
            int day = Integer.parseInt(parts[1]);
            LocalDate d = LocalDate.of(year, month, day);
            return d + " " + parts[2];
        } catch (RuntimeException e) {
            // 日期解析不了就原样返回，至少时间列不会空着
            return time;
        }
    }

    /** 级别 + 优先级都从正文里认；认不出按 info。 */
    private static String detectLevel(String message) {
        if (message == null || message.isBlank()) {
            return "info";
        }
        Matcher b = BRACKET_LEVEL.matcher(message);
        if (b.find()) {
            String token = b.group(1).toUpperCase(Locale.ROOT);
            return token.length() == 1 ? numericPriority(token) : namedPriority(token);
        }
        String lower = message.toLowerCase(Locale.ROOT);
        // 传统 syslog 正文里的关键字。顺序从重到轻，先命中先用。
        if (lower.contains("critical") || lower.contains("crit:")) return "crit";
        if (lower.contains("emerg")) return "emerg";
        if (lower.contains("alert")) return "alert";
        if (lower.contains("error") || lower.contains("failed") || lower.contains("failure")) {
            return "err";
        }
        if (lower.contains("warn")) return "warning";
        if (lower.contains("notice")) return "notice";
        return "info";
    }

    private static String numericPriority(String n) {
        return switch (n) {
            case "0" -> "emerg";
            case "1" -> "alert";
            case "2" -> "crit";
            case "3" -> "err";
            case "4" -> "warning";
            case "5" -> "notice";
            case "6" -> "info";
            default -> "debug";
        };
    }

    private static String namedPriority(String token) {
        return switch (token) {
            case "EMERG" -> "emerg";
            case "ALERT" -> "alert";
            case "CRIT", "CRITICAL" -> "crit";
            case "ERR", "ERROR" -> "err";
            case "WARN", "WARNING" -> "warning";
            case "NOTICE" -> "notice";
            case "DEBUG" -> "debug";
            default -> "info";
        };
    }

    /** 优先级 → 中文标签。前端表格与筛选下拉都读这一份。 */
    public static String priorityLabel(String priority) {
        return switch (priority == null ? "" : priority) {
            case "emerg" -> "紧急";
            case "alert" -> "警报";
            case "crit" -> "严重";
            case "err" -> "错误";
            case "warning" -> "警告";
            case "notice" -> "通知";
            case "info" -> "信息";
            case "debug" -> "调试";
            default -> priority == null ? "" : priority;
        };
    }

    /** 优先级 → 界面 tag 的语义色（danger / warning / info）。 */
    public static String priorityTone(String priority) {
        return switch (priority == null ? "" : priority) {
            case "emerg", "alert", "crit", "err" -> "danger";
            case "warning" -> "warning";
            default -> "info";
        };
    }

    /** 服务下拉的候选：日志里出现过的服务名去重排序。 */
    public static List<String> services(List<Line> lines) {
        var names = new java.util.TreeSet<String>();
        for (Line line : lines) {
            if (line.service() != null && !line.service().isBlank()) names.add(line.service());
        }
        return new ArrayList<>(names);
    }

    /** 供接口返回用：把记录摊成 Map，字段名与前端列一致。 */
    public static Map<String, Object> toMap(Line l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", l.time());
        m.put("priority", l.priority());
        m.put("priorityLabel", priorityLabel(l.priority()));
        m.put("priorityTone", priorityTone(l.priority()));
        m.put("service", l.service());
        m.put("message", l.message());
        m.put("raw", l.raw());
        return m;
    }

    /**
     * 传统 syslog 的时间是「月 日 时:分:秒」，没有年份也没有时区。
     * 这里只负责给测试一个稳定的入口，业务侧直接用 {@link #parse}。
     */
    static Instant classicToInstant(String time, int year) {
        String norm = normalizeClassic(time, year);
        try {
            return java.time.LocalDateTime
                .parse(norm, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                .atZone(ZoneId.systemDefault()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
