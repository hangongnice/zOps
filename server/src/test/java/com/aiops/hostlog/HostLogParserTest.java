package com.aiops.hostlog;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主机日志解析的回归。
 *
 * <p>解析错了不会报错、只会「显示得不对」，是最难被用户说清楚的一类问题，
 * 所以每种输入形态都钉一条：journalctl short-iso、传统 syslog、多行栈帧、认不出的行。
 */
class HostLogParserTest {

    @Test
    @DisplayName("journalctl short-iso：拆出时间/服务/正文，丢掉主机名")
    void parsesShortIso() {
        String text = "2026-11-13T18:09:42+0800 web01 sshd[1234]: Accepted publickey for root";
        List<HostLogParser.Line> lines = HostLogParser.parse(text, 2026);
        assertEquals(1, lines.size());
        HostLogParser.Line l = lines.get(0);
        assertEquals("2026-11-13T18:09:42+0800", l.time());
        assertEquals("sshd", l.service());
        assertEquals("Accepted publickey for root", l.message());
        assertEquals("info", l.priority());
    }

    @Test
    @DisplayName("正文里的失败关键字要标成错误级，而不是一律 info")
    void detectsErrorLevel() {
        List<HostLogParser.Line> lines = HostLogParser.parse(
            "2026-11-13T18:09:42+0800 web01 sshd[9]: Failed password for root", 2026);
        assertEquals("err", lines.get(0).priority());
        assertEquals("错误", HostLogParser.priorityLabel("err"));
        assertEquals("danger", HostLogParser.priorityTone("err"));
    }

    @Test
    @DisplayName("传统 syslog：月日时分秒补上年份，服务名去掉 pid")
    void parsesClassicSyslog() {
        String text = "Nov 13 18:09:42 web01 cron[99]: (root) CMD (/usr/bin/backup)";
        HostLogParser.Line l = HostLogParser.parse(text, 2026).get(0);
        assertEquals("2026-11-13 18:09:42", l.time());
        assertEquals("cron", l.service());
        assertEquals("(root) CMD (/usr/bin/backup)", l.message());
    }

    @Test
    @DisplayName("多行异常栈并回上一条，不产生一堆无时间戳的散行")
    void mergesStackTrace() {
        String text = String.join("\n",
            "2026-11-13T18:09:42+0800 web01 app[1]: java.lang.IllegalStateException: boom",
            "    at com.acme.Foo.bar(Foo.java:10)",
            "    at com.acme.Main.run(Main.java:3)");
        List<HostLogParser.Line> lines = HostLogParser.parse(text, 2026);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).message().contains("at com.acme.Foo.bar"));
        assertTrue(lines.get(0).raw().contains("Main.run"));
    }

    @Test
    @DisplayName("认不出的行整行进消息，不丢内容")
    void keepsUnknownLines() {
        List<HostLogParser.Line> lines = HostLogParser.parse("-- Logs begin at ... --", 2026);
        assertEquals(1, lines.size());
        assertEquals("-- Logs begin at ... --", lines.get(0).message());
        assertFalse(lines.get(0).raw().isEmpty());
    }

    @Test
    @DisplayName("journalctl 的 <N> 优先级前缀转成级别名")
    void parsesNumericPriority() {
        List<HostLogParser.Line> lines = HostLogParser.parse(
            "2026-11-13T18:09:42+0800 web01 sshd[9]: <3>something broke", 2026);
        assertEquals("err", lines.get(0).priority());
    }

    @Test
    @DisplayName("服务名去重并排序，供下拉框使用")
    void collectsServices() {
        String text = String.join("\n",
            "2026-11-13T18:09:42+0800 web01 sshd[1]: a",
            "2026-11-13T18:09:43+0800 web01 cron[2]: b",
            "2026-11-13T18:09:44+0800 web01 sshd[3]: c");
        List<String> services = HostLogParser.services(HostLogParser.parse(text, 2026));
        assertEquals(List.of("cron", "sshd"), services);
    }

    @Test
    @DisplayName("空输入返回空列表，不抛异常")
    void emptyInput() {
        assertTrue(HostLogParser.parse("", 2026).isEmpty());
        assertTrue(HostLogParser.parse(null, 2026).isEmpty());
    }
}
