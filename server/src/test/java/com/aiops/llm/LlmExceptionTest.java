package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 异常到用户提示的映射：本地拒绝不能被包装成「HTTP -1」。 */
class LlmExceptionTest {

    @Test
    @DisplayName("本地拒绝（无 HTTP 状态码）直接返回原提示")
    void permanentWithoutStatusCode_returnsMessageDirectly() {
        LlmException e = new LlmException(LlmException.Kind.PERMANENT,
            "今日免费模型调用次数已用完，请在设置里填写自己的 API Key");

        assertEquals("今日免费模型调用次数已用完，请在设置里填写自己的 API Key",
            e.friendlyMessage());
        assertFalse(e.friendlyMessage().contains("HTTP -1"));
    }

    @Test
    @DisplayName("带 HTTP 状态码的永久错误仍按原口径映射")
    void permanentWithStatusCode_mapsAsBefore() {
        LlmException e = new LlmException(LlmException.Kind.PERMANENT,
            "invalid api key", 401, null);

        assertEquals("模型 API Key 无效或已过期，请检查系统设置里的 Key",
            e.friendlyMessage());
    }

    @Test
    @DisplayName("429 额度错误保留上游说明")
    void permanent429_keepsUpstreamMessage() {
        LlmException e = new LlmException(LlmException.Kind.PERMANENT,
            "insufficient balance", 429, null);

        assertEquals("模型账户额度已用尽，请充值或更换 API Key：insufficient balance",
            e.friendlyMessage());
    }

    @Test
    @DisplayName("瞬时错误带网络前缀")
    void transient_prefixesNetworkHint() {
        LlmException e = new LlmException(LlmException.Kind.TRANSIENT,
            "连接超时", -1, null);

        assertEquals("调用模型超时或网络中断：连接超时", e.friendlyMessage());
    }
}
