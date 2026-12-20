package com.aiops.llm;

import com.aiops.common.BizException;
import java.io.IOException;
import java.time.Duration;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

/** 将输入框录制的音频转发到官方语音服务，不记录录音或识别文本。 */
final class DeepSeekSpeech {
    private static final RestClient CLIENT = client();
    private static RestClient client() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(75));
        return RestClient.builder().baseUrl("https://api.deepseek.com").requestFactory(factory).build();
    }

    record Transcript(String text) {}

    static String transcribe(MultipartFile file, String key) {
        return transcribe(file, key, CLIENT);
    }

    static String transcribeBytes(byte[] bytes, String filename, String key) {
        return transcribeBytes(bytes, filename, key, CLIENT);
    }

    static String transcribe(MultipartFile file, String key, RestClient client) {
        if (key == null || key.isBlank()) throw new BizException(400, "请在模型设置中填写个人 DeepSeek API Key");
        if (file.isEmpty() || file.getSize() > 8L * 1024 * 1024)
            throw new BizException(400, "录音为空或超过 8 MiB");
        try {
            return transcribeBytes(file.getBytes(), "speech.wav", key, client);
        } catch (IOException e) {
            throw new BizException(502, "录音读取失败或语音服务连接超时");
        }
    }

    static String transcribeBytes(byte[] bytes, String filename, String key, RestClient client) {
        if (key == null || key.isBlank()) throw new BizException(400, "请在模型设置中填写个人 DeepSeek API Key");
        if (bytes == null || bytes.length == 0 || bytes.length > 8L * 1024 * 1024)
            throw new BizException(400, "录音为空或超过 8 MiB");
        String safeName = (filename == null || filename.isBlank()) ? "speech.wav" : filename;
        try {
            var form = new LinkedMultiValueMap<String, Object>();
            form.add("file", new ByteArrayResource(bytes) {
                @Override public String getFilename() { return safeName; }
            });
            var result = client.post().uri("/v1/tools/asr").headers(h -> h.setBearerAuth(key))
                .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().body(Transcript.class);
            if (result == null || result.text() == null || result.text().isBlank())
                throw new BizException(422, "没有识别到语音，请重新录制");
            return result.text().trim();
        } catch (RestClientResponseException e) {
            String reason = switch (e.getStatusCode().value()) {
                case 401, 403 -> "请检查个人 DeepSeek Key 及工具 API 权限";
                case 402 -> "DeepSeek 账户余额不足";
                case 400, 413, 422 -> "请重新录制 120 秒以内的音频";
                case 429 -> "语音服务请求过于频繁，请稍后重试";
                default -> "语音服务暂时不可用，请稍后重试";
            };
            throw new BizException(502, reason);
        } catch (RestClientException e) {
            throw new BizException(502, "录音读取失败或语音服务连接超时");
        }
    }
}
