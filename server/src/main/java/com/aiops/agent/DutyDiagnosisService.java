package com.aiops.agent;

import org.springframework.stereotype.Service;

/** 无人值守巡检用的只读诊断入口。 */
@Service
public class DutyDiagnosisService {

    private final AgentRunService runs;

    public DutyDiagnosisService(AgentRunService runs) {
        this.runs = runs;
    }

    public record Outcome(Long sessionId, String severity, String rootCause,
                          String summary, boolean finished) {
    }

    /** 巡检提示词：只查用户点名的项目、只读、给结论、不许编造；无人值守，禁止反问。 */
    public static String buildPrompt(String focus) {
        return "这是一次定时巡检，不是用户提问，而且现在没有人会看、也没有人能回答你。\n"
            + "只检查下面这些项目：" + focus + "\n\n"
            + "不要检查上面没有提到的内容，也不要自行扩大范围。\n"
            + "每一项自己决定用哪些只读命令核实，禁止任何修改操作。\n"
            + "不要向用户提问，不要输出可点击的选项卡（genui）；需要取舍时，"
            + "按你认为最合理的一项自行决定并继续。\n"
            + "检查完成后给出结论：是否异常、依据是什么、建议怎么处理。\n"
            + "如果一切正常，请明确说明正常，不要编造问题。";
    }

    /** 只有 high / medium 才算异常，避免 low 把用户吵醒。 */
    public static boolean isAbnormal(String severity) {
        return "high".equalsIgnoreCase(severity) || "medium".equalsIgnoreCase(severity);
    }

    /** 跑完了但严重度无法识别：证据不足，既不能报异常也不能报健康。 */
    public static boolean isUnknown(String severity) {
        return severity == null || severity.isBlank() || "unknown".equalsIgnoreCase(severity);
    }

    public static String summarize(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 1000 ? text.substring(0, 1000) : text;
    }

    /** 真正跑一次只读诊断。由 InspectionEngine 调用。 */
    public Outcome run(String operator, Long hostId, String prompt, String title) {
        return runs.runDutyDiagnosis(operator, hostId, prompt, title);
    }
}
