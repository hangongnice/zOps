package com.aiops.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 公网部署的浏览器侧防线。
 *
 * <p>这套系统持有全部被管主机的 SSH 凭据，管理台一旦被点击劫持或 XSS，
 * 攻击者就能诱导管理员批准高危命令。响应头是成本最低、收益最高的一层。
 */
class SecurityHeadersTest {

    private MockHttpServletResponse run(boolean secure) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/ping");
        req.setSecure(secure);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new AuthInterceptor(null, null).doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void addsBrowserHardeningHeaders() throws Exception {
        MockHttpServletResponse res = run(false);

        assertEquals("nosniff", res.getHeader("X-Content-Type-Options"));
        assertEquals("DENY", res.getHeader("X-Frame-Options"));
        assertEquals("no-referrer", res.getHeader("Referrer-Policy"));
        String policy = res.getHeader("Permissions-Policy");
        assertTrue(policy.contains("camera=()"), "摄像头没有功能使用，必须全禁：" + policy);
        // 语音输入已恢复：只允许同源页面调用麦克风，第三方嵌入仍然拿不到
        assertTrue(policy.contains("microphone=(self)"),
            "同源语音输入需要麦克风权限，但只应放行 self：" + policy);
        assertFalse(policy.contains("microphone=()"),
            "麦克风被全禁会让运维助手的录音直接失败：" + policy);
        assertTrue(policy.contains("geolocation=()"), "定位没有功能使用，必须全禁：" + policy);
    }

    /** 语音输入在 /api 全部接口上都可用：策略头必须是每个 api 响应都带上。 */
    @Test
    void microphoneIsAllowedOnApiResponsesIncludingSpeechEndpoints() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/llm/my/speech/transcribe");
        MockHttpServletResponse res = new MockHttpServletResponse();
        new AuthInterceptor(null, null).doFilter(req, res, new MockFilterChain());

        String policy = res.getHeader("Permissions-Policy");
        assertTrue(policy != null && policy.contains("microphone=(self)"), String.valueOf(policy));
        assertTrue(policy.contains("camera=()"));
    }

    @Test
    void cspForbidsFramingAndForeignScripts() throws Exception {
        String csp = run(false).getHeader("Content-Security-Policy");

        assertTrue(csp.contains("frame-ancestors 'none'"));
        assertTrue(csp.contains("default-src 'self'"));
        assertTrue(csp.contains("base-uri 'self'"));
    }

    @Test
    void hstsOnlyWhenRequestIsHttps() throws Exception {
        assertNull(run(false).getHeader("Strict-Transport-Security"),
            "明文请求不应下发 HSTS");

        String hsts = run(true).getHeader("Strict-Transport-Security");
        assertTrue(hsts != null && hsts.contains("max-age="),
            "HTTPS 请求应下发 HSTS");
    }

    @Test
    void spoofedForwardedProtoDoesNotTurnPlainHttpIntoSecureRequest() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/ping");
        req.addHeader("X-Forwarded-Proto", "https");
        MockHttpServletResponse res = new MockHttpServletResponse();
        new AuthInterceptor(null, null).doFilter(req, res, new MockFilterChain());
        assertNull(res.getHeader("Strict-Transport-Security"),
            "直连客户端伪造 X-Forwarded-Proto 不应被当成 HTTPS");
    }
}
