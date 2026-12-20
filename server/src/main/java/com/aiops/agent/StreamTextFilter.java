package com.aiops.agent;

/**
 * 流式正文的「能给人看什么」过滤器。
 *
 * <p>流式输出时，内部标记可能被拆在相邻两片之间（模型输出不按边界切分），
 * 无法对整段文本做正则替换；也不能等到结尾再过滤，否则 {@code <think>} 和
 * {@code ---ROOT-CAUSE---} 这类内部标记会逐字显示出来。
 *
 * <p>做法是一个三态机（正文 / 思考中 / 结论块中），加上「尾巴扣住」策略：
 * 缓冲区末尾若是某个标记的真前缀（可能下一片就把它补全），就先扣住不发。
 */
public final class StreamTextFilter {

    private static final String OPEN_THINK = "<think>";
    private static final String CLOSE_THINK = "</think>";
    private static final String OPEN_REPORT = "---REPORT---";
    private static final String CLOSE_REPORT = "---END---";
    private static final String[] ALL_MARKERS = {
        OPEN_THINK, CLOSE_THINK, OPEN_REPORT, CLOSE_REPORT
    };

    private enum State { OUT, THINK, REPORT }

    private State state = State.OUT;
    private final StringBuilder buf = new StringBuilder();

    /**
     * 喂入一个正文增量。
     *
     * @return 这一片里**已经确定可以展示**的部分；没有则空串
     */
    public String accept(String chunk) {
        if (chunk != null && !chunk.isEmpty()) {
            buf.append(chunk);
        }
        return drain(false);
    }

    /** 流结束时调用：把扣住的不确定尾巴全部吐出。 */
    public String flush() {
        String out = drain(true);
        state = State.OUT;
        return out;
    }

    private String drain(boolean finalDrain) {
        StringBuilder out = new StringBuilder();

        while (true) {
            if (state == State.THINK) {
                int i = buf.indexOf(CLOSE_THINK);
                if (i < 0) {
                    hold(out, CLOSE_THINK, finalDrain);
                    return out.toString();
                }
                consume(i + CLOSE_THINK.length());
                state = State.OUT;
                continue;
            }

            if (state == State.REPORT) {
                int i = buf.indexOf(CLOSE_REPORT);
                if (i < 0) {
                    hold(out, CLOSE_REPORT, finalDrain);
                    return out.toString();
                }
                consume(i + CLOSE_REPORT.length());
                state = State.OUT;
                continue;
            }

            // OUT：找缓冲区里最靠前的标记起点
            int best = -1;
            String which = null;
            for (String marker : ALL_MARKERS) {
                int i = buf.indexOf(marker);
                if (i >= 0 && (best < 0 || i < best)) {
                    best = i;
                    which = marker;
                }
            }
            if (best < 0) {
                hold(out, null, finalDrain);
                return out.toString();
            }

            out.append(buf, 0, best);
            consume(best);
            if (OPEN_THINK.equals(which)) {
                consume(OPEN_THINK.length());
                state = State.THINK;
            } else if (OPEN_REPORT.equals(which)) {
                consume(OPEN_REPORT.length());
                state = State.REPORT;
            } else {
                // 孤立的闭合标记：模型没开块就关了块。当普通文本放行，
                // 且必须推进至少一个字符，否则 while 会原地打转。
                out.append(which.charAt(0));
                consume(1);
            }
        }
    }

    /**
     * 输出缓冲区里「肯定不是标记开头」的部分，把可能是标记前缀的尾巴扣住。
     *
     * @param marker 当前状态在等的标记；OUT 状态下传 null（对所有标记都要防）。
     *               非 null 说明还在思考块/结论块里 —— 缓冲区内容本就不该给人看，
     *               只保留尾巴，**不能**像 OUT 那样把前面的部分输出出去。
     */
    private void hold(StringBuilder out, String marker, boolean finalDrain) {
        int keep = 0;
        if (!finalDrain) {
            String[] candidates = marker == null ? ALL_MARKERS : new String[]{marker};
            for (String m : candidates) {
                int max = Math.min(m.length() - 1, buf.length());
                for (int len = max; len > keep; len--) {
                    if (m.startsWith(buf.substring(buf.length() - len))) {
                        keep = len;
                        break;
                    }
                }
            }
        }
        if (marker != null) {
            consume(buf.length() - keep);
            return;
        }
        int cut = buf.length() - keep;
        out.append(buf, 0, cut);
        consume(cut);
    }

    private void consume(int n) {
        buf.delete(0, n);
    }
}
