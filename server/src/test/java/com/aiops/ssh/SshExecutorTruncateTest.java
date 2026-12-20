package com.aiops.ssh;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 超长输出的截断必须落在 UTF-8 字符边界上。
 *
 * <p>按字节直接切（{@code new String(bytes, 0, MAX, UTF_8)}）很容易切在一个
 * 多字节字符（中文、emoji）中间，解出来是一个替换字符 U+FFFD。而这段被污染的
 * 内容会落进审计库，也会作为证据喂给模型 —— 模型看到的是一串乱码，
 * 还可能据此误判命令输出。
 */
class SshExecutorTruncateTest {

    private static final int MAX_OUTPUT_BYTES = 512 * 1024;

    private final SshExecutor executor = new SshExecutor();

    @Test
    @DisplayName("短输出原样返回，不加截断提示")
    void shortOutput_untouched() {
        String s = "Filesystem  Use%  Mounted on\n/dev/sda1  87%  /";
        assertEquals(s, executor.truncate(s));
    }

    @Test
    @DisplayName("中文超长输出：截断后不能出现替换字符")
    void longChineseOutput_hasNoReplacementChar() {
        // 每个汉字 3 字节，60 万个字符远超 512KB
        String s = "中".repeat(200_000);

        String out = executor.truncate(s);

        assertTrue(out.endsWith("（输出过长已截断）"), "应带截断提示");
        assertFalse(out.contains("�"),
            "截断切在了多字节字符中间，产生了替换字符");
    }

    @Test
    @DisplayName("emoji（4 字节字符）同样不能切坏")
    void longEmojiOutput_hasNoReplacementChar() {
        String s = "🚀".repeat(200_000);

        String out = executor.truncate(s);

        assertFalse(out.contains("�"), "4 字节字符被切坏");
    }

    @Test
    @DisplayName("截断结果必须是原文的前缀（没有多切也没有错位）")
    void truncatedResult_isPrefixOfOriginal() {
        String s = "磁盘使用率告警".repeat(100_000);

        String out = executor.truncate(s);
        String prefix = out.substring(0, out.lastIndexOf('\n'));

        assertTrue(s.startsWith(prefix), "截断后的内容不是原文前缀，说明边界算错了");
        assertTrue(prefix.getBytes(StandardCharsets.UTF_8).length <= MAX_OUTPUT_BYTES,
            "截断后仍超过上限");
    }

    @Test
    @DisplayName("正好等于上限：不截断")
    void exactlyAtLimit_untouched() {
        // 用 ASCII 精确凑到上限
        String s = "a".repeat(MAX_OUTPUT_BYTES);
        assertEquals(s, executor.truncate(s));
    }

    @Test
    @DisplayName("null 与空串：返回空串，不抛异常")
    void nullAndEmpty_areSafe() {
        assertEquals("", executor.truncate(null));
        assertEquals("", executor.truncate(""));
    }
}
