package com.aiops.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConversationIntentTest {

    @Test
    void explicitRestrictionsOptOutOfPanelTools() {
        assertTrue(ConversationIntent.requestsTextOnlyPanel("请不要调用任何工具，只给会诊意见。"));
        assertTrue(ConversationIntent.requestsTextOnlyPanel("继续会诊，但等我确认。不要读取主机。"));
        assertFalse(ConversationIntent.requestsTextOnlyPanel("为什么日志里写着“不调用工具”？"));
        assertFalse(ConversationIntent.requestsTextOnlyPanel("请先读主机状态，再用文字总结。"));
    }

    @Test
    void greetings_areRecognized() {
        for (String s : new String[]{
            "你好", "您好！", "hello", "Hi~", "在吗？", "谢谢", "你好呀",
            "测试", " 你好 ", "你好你好", "好的", "收到"
        }) {
            assertTrue(ConversationIntent.isGreetingOnly(s), "应识别为寒暄：" + s);
        }
    }

    @Test
    void messagesWithRealTasks_areNotGreetings() {
        for (String s : new String[]{
            "你好，帮我看下磁盘", "看看 nginx 502", "", "1",
            "部署 nginx", "测试一下磁盘", "hi there", "帮我排查昨晚的告警"
        }) {
            assertFalse(ConversationIntent.isGreetingOnly(s), "不应识别为寒暄：" + s);
        }
    }
}
