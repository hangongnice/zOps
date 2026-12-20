package com.aiops.gateway;

import com.aiops.common.BizException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
class BotReplyHttp {
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, Token> tokens = new LinkedHashMap<>(16, .75f, true);
    private record Token(String app, byte[] secretHash, String value, long expires) {
        @Override public String toString() { return "bot token"; }
    }

    BotReplyHttp(ObjectMapper json) { this.json = json; }

    String token(GatewayAccount a, URI endpoint, Map<String,String> fields, String tokenKey, String expiryKey) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(a.secret().getBytes(StandardCharsets.UTF_8));
        String key = a.provider() + ":" + a.id();
        synchronized (tokens) {
            Token cached = tokens.get(key);
            if (cached != null && cached.expires > System.currentTimeMillis() && a.appId().equals(cached.app)
                && Arrays.equals(hash,cached.secretHash)) return cached.value;
        }
        JsonNode body = post(endpoint, Map.of(), fields);
        String value = body.path(tokenKey).asText("");
        if ("feishu".equals(a.provider()) && body.path("code").asInt(0) == 99991400) throw new BizException(429,"获取飞书凭证触发频率限制");
        if (value.isBlank() || value.length() > 4096 || body.path("code").asInt(0) != 0)
            throw new IOException("平台访问凭证获取失败");
        long seconds = Math.min(7200, body.path(expiryKey).asLong(0));
        if (seconds > 120) synchronized (tokens) {
            tokens.put(key,new Token(a.appId(),hash,value,System.currentTimeMillis() + (seconds - 120) * 1000));
            if (tokens.size() > 64) tokens.remove(tokens.keySet().iterator().next());
        }
        return value;
    }

    JsonNode post(URI endpoint, Map<String,String> headers, Object fields) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(12))
            .header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(fields)));
        headers.forEach(req::header);
        var pending = client.sendAsync(req.build(),HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(),65536));
        HttpResponse<byte[]> res;
        try { res = pending.get(12,java.util.concurrent.TimeUnit.SECONDS); }
        finally { if (!pending.isDone()) pending.cancel(true); }
        if (res.statusCode() == 429) throw new BizException(429,"消息平台已限制请求频率，请稍后重试");
        if (res.statusCode() == 400 || res.statusCode() == 401 || res.statusCode() == 403 || res.statusCode() == 404)
            throw new BizException(502,"消息平台拒绝请求（HTTP " + res.statusCode() + "）");
        if (res.statusCode() < 200 || res.statusCode() >= 300)
            throw new IOException("消息平台返回 HTTP " + res.statusCode());
        try { return json.readTree(res.body()); } catch (RuntimeException e) { throw new IOException("消息平台响应格式错误"); }
    }

    static String clipped(String text, int limit) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("回复为空");
        if (text.codePointCount(0,text.length()) <= limit) return text;
        return text.substring(0,text.offsetByCodePoints(0,limit - 1)) + "…";
    }

    static boolean permits(GatewayAccount a, String sender) {
        return a.allowedSender() != null && sender != null && !sender.isBlank()
            && a.allowedSender().lines().anyMatch(sender::equals);
    }
}
