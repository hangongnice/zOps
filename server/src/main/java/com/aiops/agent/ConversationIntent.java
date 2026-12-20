package com.aiops.agent;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 识别会改变本轮执行方式的明确表达。
 *
 * <p>「你好」「在吗」这类消息不包含任何任务信息。以前它们会照常进入专家会诊，
 * 会诊再把一句问候脑补成一个部署任务并自动执行 —— 用户什么都没要求，
 * 机器却被改了。这类消息只应该回一句「请告诉我你想做什么」。
 *
 * <p>判定故意保守：整句话必须只由问候/道谢/测试词组成，且长度有限；
 * 「你好，帮我看下磁盘」这种带任务的句子不会被误判。
 */
public final class ConversationIntent {

    private static final Pattern NO_PANEL_TOOLS = Pattern.compile(
        "(?:^|[，。！？、,.!?：:；;\\n])\\s*(?:请\\s*)?(?:不(?:要|得)?|禁止)"
            + "(?:调用(?:任何)?工具|执行(?:任何)?命令|(?:读取|访问|连接)(?:任何)?主机)");

    private static final Pattern REVIEW_ONLY = Pattern.compile(
        "(?:^|[，。！？、,.!?：:；;\\n])\\s*(?:请|帮我|请帮我)?(?:先)?"
        + "(?:只(?:做|给|要|需|需要|进行)?(?:评审|分析|审查|评估|方案|建议|会诊|评估方案|文字)|"
        + "(?:不要|禁止|不允许|先别|暂不|不做|不进行)(?:实际|任何)?(?:修改|变更|部署|发布|执行)|"
        + "评审(?:一下)?(?:这|当前|本次|现有|部署|发布|方案)|等我确认)");

    static boolean reviewOnly(String text) {
        return text != null && REVIEW_ONLY.matcher(text).find();
    }

    private static final List<String> GREETINGS = List.of(
        "你好", "您好", "嗨", "哈喽", "hi", "hello", "hey",
        "在吗", "在么", "在不在", "在嘛",
        "早上好", "上午好", "中午好", "下午好", "晚上好", "晚安",
        "谢谢", "多谢", "感谢", "thanks", "thankyou", "test", "测试",
        "好的", "收到", "明白", "ok", "嗯",
        // 常见语气词：允许「你好呀」「您好啊」「你好吗」这类变体
        "呀", "啊", "呢", "哦", "啦", "哈", "吗"
    );

    private ConversationIntent() {
    }

    static boolean requestsTextOnlyPanel(String text) {
        return text != null && NO_PANEL_TOOLS.matcher(text).find();
    }

    public static boolean isGreetingOnly(String text) {
        if (text == null) {
            return false;
        }
        String s = text.toLowerCase(Locale.ROOT).trim();
        if (s.isEmpty() || s.length() > 24) {
            return false;
        }
        // 去掉空白与常见中英文标点，避免「你好！」「hi~」漏判
        s = s.replaceAll("[\\s，。！？、,.!?~～…：:；;\"'“”‘’]+", "");
        if (s.isEmpty()) {
            return false;
        }

        boolean matched = false;
        boolean progressed = true;
        while (progressed && !s.isEmpty()) {
            progressed = false;
            for (String g : GREETINGS) {
                if (s.startsWith(g)) {
                    s = s.substring(g.length());
                    matched = true;
                    progressed = true;
                    break;
                }
            }
        }
        return matched && s.isEmpty();
    }
}
