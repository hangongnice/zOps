package com.aiops.agent;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 无人值守巡检时的自动回答。
 *
 * <p>巡检没有人在屏幕前，模型如果停下来输出选项卡或反问，这一轮就会以「问题」结束，
 * 巡检拿不到结论（以前还会被记成"正常"）。这里在无人值守运行里替用户回答：
 * 有推荐项就选推荐项，没有就选第一项；表单/自由提问则告诉模型"自己决定，别再问"。
 *
 * <p>只解析 genui 围栏（协议见 {@code web/src/utils/genui.ts}）。
 * 模型写的 JSON 不合法时按"没有选项卡"处理，绝不猜。
 */
final class AutoAnswer {

    /** 没有可选项时给模型的统一答复。 */
    static final String PROCEED = "（无人值守巡检）没有人在看，也不会有人回答你的问题。"
        + "请按你认为最合理的方案自行决定并继续，不要再询问用户。";

    /** genui 围栏正文；非贪婪到第一个闭合围栏。 */
    private static final Pattern FENCE = Pattern.compile("(?s)```genui\\s*(.*?)```");

    private static final int MAX_OPTIONS = 8;
    private static final int MAX_LABEL = 200;

    private AutoAnswer() {
    }

    /** 自动回复：真正发回给模型的话，以及给界面看的一句说明。 */
    record Reply(String text, String note) {
    }

    /**
     * 从助手这一轮的回复里挑出自动回复；没有需要回答的内容返回 null。
     *
     * <p>三种情况：① genui 选项卡 → 选推荐项/第一项；② 表单 → 让模型自己决定；
     * ③ 没有选项卡但明显在问问题 → 同样让模型自己决定。
     */
    static Reply pick(String text, ObjectMapper mapper) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Reply fromGenUi = fromGenUi(text, mapper);
        if (fromGenUi != null) {
            return fromGenUi;
        }
        if (looksLikeQuestion(text)) {
            return new Reply(PROCEED, "问题没有可选项，已自动决定继续排查");
        }
        return null;
    }

    static Reply fromGenUi(String text, ObjectMapper mapper) {
        Matcher m = FENCE.matcher(text);
        if (!m.find()) {
            return null;
        }
        JsonNode spec;
        try {
            spec = mapper.readTree(m.group(1).trim());
        } catch (RuntimeException e) {
            return null;
        }
        if (spec == null || !spec.isObject()) {
            return null;
        }
        String type = spec.path("type").asText("");
        JsonNode options = spec.path("options");
        if (!options.isArray()) {
            // 表单要用户填内容，无人值守填不了 —— 直接让模型自己判断
            return "form".equals(type)
                ? new Reply(PROCEED, "巡检需要补充信息，已让 AI 自行判断继续")
                : null;
        }

        List<String> all = new ArrayList<>();
        List<String> recommended = new ArrayList<>();
        for (JsonNode o : options) {
            if (all.size() >= MAX_OPTIONS) {
                break;
            }
            String label = o.isTextual()
                ? trim(o.asText())
                : firstNonBlank(o.path("label").asText(""), o.path("title").asText(""),
                    o.path("text").asText(""));
            if (label.isBlank()) {
                continue;
            }
            String value = o.isTextual()
                ? label
                : firstNonBlank(o.path("value").asText(""), label);
            all.add(value);
            if (!o.isTextual() && o.path("recommended").asBoolean(false)) {
                recommended.add(value);
            }
        }
        if (all.isEmpty()) {
            return null;
        }

        if ("multi".equals(type)) {
            List<String> chosen = recommended.isEmpty() ? List.of(all.get(0)) : recommended;
            return new Reply("按推荐选择：" + String.join("、", chosen),
                "已自动勾选「" + String.join("、", chosen) + "」继续");
        }
        String chosen = recommended.isEmpty() ? all.get(0) : recommended.get(0);
        return new Reply(chosen, "已自动选择「" + trim(chosen) + "」继续");
    }

    /** 这一轮是不是在向用户提问（没有选项卡的纯文本反问）。 */
    static boolean looksLikeQuestion(String text) {
        String t = text.strip();
        String tail = t.length() > 200 ? t.substring(t.length() - 200) : t;
        return tail.endsWith("?") || tail.endsWith("？")
            || tail.contains("请选择") || tail.contains("你要我")
            || tail.contains("要不要") || tail.contains("需要我");
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return trim(v);
            }
        }
        return "";
    }

    private static String trim(String s) {
        String v = s == null ? "" : s.strip();
        return v.length() > MAX_LABEL ? v.substring(0, MAX_LABEL) : v;
    }
}
