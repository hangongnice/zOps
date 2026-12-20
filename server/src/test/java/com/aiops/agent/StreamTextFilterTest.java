package com.aiops.agent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 流式正文的「该显示什么」过滤器。
 *
 * <p>流式输出时这些标记会跨分片断开，无法对整段文本做正则替换，必须逐片处理：
 * 思考内容与结论块在到达时就要吞掉，否则 {@code <think>} 和 {@code ---ROOT-CAUSE---}
 * 这类内部标记会直接显示出来。
 */
class StreamTextFilterTest {

    private StreamTextFilter filter;

    @BeforeEach
    void setUp() {
        filter = new StreamTextFilter();
    }

    private String feed(String... chunks) {
        StringBuilder out = new StringBuilder();
        for (String c : chunks) {
            out.append(filter.accept(c));
        }
        out.append(filter.flush());
        return out.toString();
    }

    @Test
    void 纯正文原样透传() {
        assertEquals("磁盘满了，先清理日志。", feed("磁盘满了，", "先清理日志。"));
    }

    @Test
    void 思考块在同一片内_直接吞掉() {
        assertEquals("答案在这里", feed("<think>让我想想</think>答案在这里"));
    }

    @Test
    void 思考块跨片断开_一个字符都不漏出去() {
        // "<think>" 与 "</think>" 都被拆在两片里，中间那段思考一个字都不能露出去
        assertEquals("甲乙", feed("甲<thi", "nk>这些不该出现</thin", "k>乙"));
    }

    @Test
    void 结束标记本身跨片_仍能正确闭合() {
        assertEquals("后面", feed("<think>思考</thin", "k>后面"));
    }

    @Test
    void 思考在正文之后_正文照常显示思考静默丢弃() {
        assertEquals("先说一句", feed("先说一句", "<think>再想一下</think>"));
    }

    @Test
    void 结论块整块吞掉_不泄漏内部字段名() {
        String out = feed("故障已定位。",
            "---REPORT---",
            "SEVERITY: high\nROOT-CAUSE: 磁盘满\n---END---");
        assertEquals("故障已定位。", out);
    }

    @Test
    void 结论块跨片_同样整块吞掉() {
        assertEquals("排查完毕", feed("排查完毕", "---REP", "ORT---SEVERITY: hi", "---EN", "D---"));
    }

    @Test
    void 结论块之后还有正文_继续透出() {
        assertEquals("前段后段", feed("前段", "---REPORT---SEVERITY: hi---END---", "后段"));
    }

    @Test
    void 正文结尾是小于号_先扣住不误伤() {
        // "<" 单独看可能是 <think> 的开头，也可能是正文的一部分：
        // 下一片没来之前不能吐，否则 "<thi" 会先闪一下再被吞掉。
        assertEquals("a ", filter.accept("a <"));
        // 补上 "b> c" 后 "<b" 已不可能是标记开头，于是连扣着的 "<" 一起放行
        assertEquals("<b> c", filter.accept("b> c") + filter.flush());
    }

    @Test
    void 扣住的尾巴在流结束时补吐() {
        assertEquals("结尾是<", feed("结尾是<"));
    }

    @Test
    void 多段思考交替出现_每段都被吞() {
        assertEquals("AB", feed("A<thi", "nk>x</think>B<", "think>y</think>"));
    }

    @Test
    void 空分片不影响输出() {
        assertEquals("文字", feed("", "文", "", "字"));
    }
}
