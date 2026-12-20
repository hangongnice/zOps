package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.llm.LlmConfigService;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 消息网关多模态预处理器：将微信 / 飞书 / QQ 传入的图片和语音安全下载并转换为 Agent 可消费的输入。
 *
 * <p>安全边界：
 * <ul>
 *   <li>所有外部媒体 URL 必须为 HTTPS 且命中各平台官方域名白名单，防止 SSRF。</li>
 *   <li>图片强制按文件头魔数识别（PNG/JPEG/WebP/GIF），单张限制 4 MiB。</li>
 *   <li>语音复用平台已有的 DeepSeek ASR（{@link LlmConfigService#transcribeAudioForUser}），单条限制 8 MiB。</li>
 * </ul>
 */
@Service
public class GatewayMediaService {
    private static final Logger log = LoggerFactory.getLogger(GatewayMediaService.class);
    private static final long MAX_IMAGE_BYTES = 4L * 1024 * 1024;
    private static final long MAX_AUDIO_BYTES = 8L * 1024 * 1024;

    public record Prepared(String text, List<String> images, String immediateReply) {}

    @FunctionalInterface
    interface Downloader {
        byte[] fetch(URI uri, Map<String, String> headers, long maxBytes) throws Exception;
    }

    private final LlmConfigService llmConfig;
    private final ObjectMapper json;
    private final Downloader downloader;
    private FeishuGateway feishu;

    @Autowired
    public GatewayMediaService(LlmConfigService llmConfig, ObjectMapper json) {
        this(llmConfig, json, defaultDownloader());
    }

    GatewayMediaService(LlmConfigService llmConfig, ObjectMapper json, Downloader downloader) {
        this.llmConfig = llmConfig;
        this.json = json;
        this.downloader = downloader;
    }

    @Autowired(required = false)
    public void setFeishuGateway(FeishuGateway feishu) {
        this.feishu = feishu;
    }

    private static Downloader defaultDownloader() {
        HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        return (uri, headers, maxBytes) -> {
            HttpRequest.Builder req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET();
            headers.forEach(req::header);
            HttpResponse<byte[]> res = client.send(req.build(),
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), maxBytes));
            if (res.statusCode() / 100 != 2) throw new IOException("下载媒体失败 HTTP " + res.statusCode());
            return res.body();
        };
    }

    public Prepared prepare(GatewayAccount account, SysUser owner, String inboundId, String rawText, String mediaJson) {
        if (mediaJson == null || mediaJson.isBlank()) {
            return new Prepared(rawText, List.of(), null);
        }
        try {
            JsonNode root = json.readTree(mediaJson);
            String kind = root.path("kind").asText("");
            return switch (kind) {
                case "feishu_image" -> handleFeishuImage(account, inboundId, rawText, root.path("imageKey").asText(""));
                case "feishu_audio" -> handleFeishuAudio(account, owner, inboundId, root.path("fileKey").asText(""));
                case "qq_attachments" -> handleQqAttachments(owner, rawText, root.path("items"));
                case "weixin_image" -> handleExternalImage("weixin", rawText, root.path("url").asText(""));
                case "weixin_audio" -> handleExternalAudio("weixin", owner, root.path("url").asText(""), "weixin-voice.wav");
                default -> new Prepared(rawText, List.of(), null);
            };
        } catch (BizException e) {
            return new Prepared(rawText, List.of(), e.getMessage());
        } catch (Exception e) {
            log.warn("处理消息网关媒体失败 provider={}：{}", account.provider(), e.getMessage());
            return new Prepared(rawText, List.of(), "媒体文件读取失败，请改发文字或在 Web 端上传附件。");
        }
    }

    private Prepared handleFeishuImage(GatewayAccount account, String inboundId, String rawText, String imageKey) throws Exception {
        if (feishu == null || !safeKey(imageKey) || !safeKey(inboundId)) {
            return new Prepared(rawText, List.of(), "当前环境无法读取飞书图片，请补充文字描述。");
        }
        String token = feishu.tenantToken(account);
        URI uri = URI.create("https://open.feishu.cn/open-apis/im/v1/messages/"
            + URLEncoder.encode(inboundId, StandardCharsets.UTF_8)
            + "/resources/" + URLEncoder.encode(imageKey, StandardCharsets.UTF_8) + "?type=image");
        byte[] bytes = downloader.fetch(uri, Map.of("Authorization", "Bearer " + token), MAX_IMAGE_BYTES);
        String dataUrl = toValidatedImageDataUrl(bytes);
        if (dataUrl == null) return new Prepared(rawText, List.of(), "不支持的图片格式（仅支持 PNG / JPG / WebP / GIF）。");
        String prompt = (rawText == null || rawText.isBlank() || "[多媒体消息]".equals(rawText))
            ? "请分析这张截图/图片中的报错或系统状态，并给出排查建议。" : rawText;
        return new Prepared(prompt, List.of(dataUrl), null);
    }

    private Prepared handleFeishuAudio(GatewayAccount account, SysUser owner, String inboundId, String fileKey) throws Exception {
        if (!llmConfig.isSpeechEnabled(owner.getId())) {
            return new Prepared(null, List.of(), "收到语音消息，请先在 Web 端「模型设置 → 语音输入」开启语音识别后再发送语音。");
        }
        if (feishu == null || !safeKey(fileKey) || !safeKey(inboundId)) {
            return new Prepared(null, List.of(), "当前无法读取飞书语音文件，请改发文字消息。");
        }
        String token = feishu.tenantToken(account);
        URI uri = URI.create("https://open.feishu.cn/open-apis/im/v1/messages/"
            + URLEncoder.encode(inboundId, StandardCharsets.UTF_8)
            + "/resources/" + URLEncoder.encode(fileKey, StandardCharsets.UTF_8) + "?type=file");
        byte[] bytes = downloader.fetch(uri, Map.of("Authorization", "Bearer " + token), MAX_AUDIO_BYTES);
        String text = llmConfig.transcribeAudioForUser(owner.getId(), bytes, "feishu-voice.ogg");
        return new Prepared(text, List.of(), null);
    }

    private Prepared handleQqAttachments(SysUser owner, String rawText, JsonNode items) throws Exception {
        List<String> images = new ArrayList<>();
        StringBuilder textBuilder = new StringBuilder();
        if (rawText != null && !rawText.isBlank() && !"[多媒体消息]".equals(rawText)) {
            textBuilder.append(rawText.trim());
        }
        boolean sawAudio = false;
        if (items != null && items.isArray()) {
            for (JsonNode item : items) {
                String kind = item.path("kind").asText("");
                String url = item.path("url").asText("");
                if ("qq_image".equals(kind) && images.size() < 4) {
                    URI uri = parseTrustedMediaUri("qq", url);
                    if (uri == null) continue;
                    byte[] bytes = downloader.fetch(uri, Map.of(), MAX_IMAGE_BYTES);
                    String dataUrl = toValidatedImageDataUrl(bytes);
                    if (dataUrl != null) images.add(dataUrl);
                } else if ("qq_audio".equals(kind) && !sawAudio) {
                    sawAudio = true;
                    if (!llmConfig.isSpeechEnabled(owner.getId())) {
                        if (textBuilder.isEmpty() && images.isEmpty()) {
                            return new Prepared(null, List.of(), "收到语音消息，请先在 Web 端「模型设置 → 语音输入」开启语音识别。");
                        }
                        continue;
                    }
                    URI uri = parseTrustedMediaUri("qq", url);
                    if (uri == null) continue;
                    byte[] bytes = downloader.fetch(uri, Map.of(), MAX_AUDIO_BYTES);
                    String name = item.path("filename").asText("qq-voice.wav");
                    String transcript = llmConfig.transcribeAudioForUser(owner.getId(), bytes, name);
                    if (!textBuilder.isEmpty()) textBuilder.append('\n');
                    textBuilder.append(transcript);
                }
            }
        }
        if (textBuilder.isEmpty() && !images.isEmpty()) {
            textBuilder.append("请分析这张截图/图片中的报错或系统状态，并给出排查建议。");
        }
        if (textBuilder.isEmpty()) {
            return new Prepared(null, List.of(), "未能解析该多媒体附件，请改发文字消息或支持的 PNG/JPG 图片。");
        }
        return new Prepared(textBuilder.toString(), images, null);
    }

    private Prepared handleExternalImage(String provider, String rawText, String url) throws Exception {
        URI uri = parseTrustedMediaUri(provider, url);
        if (uri == null) return new Prepared(null, List.of(), "图片地址不在受信任的官方媒体域内，已拒绝下载。");
        byte[] bytes = downloader.fetch(uri, Map.of(), MAX_IMAGE_BYTES);
        String dataUrl = toValidatedImageDataUrl(bytes);
        if (dataUrl == null) return new Prepared(null, List.of(), "不支持的图片格式（仅支持 PNG / JPG / WebP / GIF）。");
        String prompt = (rawText == null || rawText.isBlank() || "[多媒体消息]".equals(rawText))
            ? "请分析这张截图/图片中的报错或系统状态，并给出排查建议。" : rawText;
        return new Prepared(prompt, List.of(dataUrl), null);
    }

    private Prepared handleExternalAudio(String provider, SysUser owner, String url, String filename) throws Exception {
        if (!llmConfig.isSpeechEnabled(owner.getId())) {
            return new Prepared(null, List.of(), "收到语音消息，请先在 Web 端「模型设置 → 语音输入」开启语音识别。");
        }
        URI uri = parseTrustedMediaUri(provider, url);
        if (uri == null) return new Prepared(null, List.of(), "语音地址不在受信任的官方媒体域内，已拒绝下载。");
        byte[] bytes = downloader.fetch(uri, Map.of(), MAX_AUDIO_BYTES);
        String text = llmConfig.transcribeAudioForUser(owner.getId(), bytes, filename);
        return new Prepared(text, List.of(), null);
    }

    private static boolean safeKey(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,512}");
    }

    static URI parseTrustedMediaUri(String provider, String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return null;
        try {
            URI uri = URI.create(rawUrl.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
            if (uri.getRawUserInfo() != null) return null;
            if (uri.getPort() != -1 && uri.getPort() != 443 || uri.getFragment() != null) return null;
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean trusted = switch (provider) {
                case "qq" -> host.endsWith(".qq.com") || host.endsWith(".qpic.cn")
                    || host.endsWith(".gtimg.cn");
                case "weixin" -> host.endsWith(".weixin.qq.com") || host.endsWith(".qpic.cn")
                    || host.endsWith(".qq.com");
                case "feishu" -> host.endsWith(".feishu.cn") || host.endsWith(".larksuite.com")
                    || host.endsWith(".larkoffice.com");
                default -> false;
            };
            return trusted ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String toValidatedImageDataUrl(byte[] bytes) {
        if (bytes == null || bytes.length < 12 || bytes.length > MAX_IMAGE_BYTES) return null;
        String mime;
        if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
            && (bytes[4] & 0xFF) == 0x0D && (bytes[5] & 0xFF) == 0x0A
            && (bytes[6] & 0xFF) == 0x1A && (bytes[7] & 0xFF) == 0x0A) {
            mime = "image/png";
        } else if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            mime = "image/jpeg";
        } else if (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8') {
            mime = "image/gif";
        } else if (bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
            && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            mime = "image/webp";
        } else {
            return null;
        }
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }
}
