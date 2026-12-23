package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.llm.LlmConfigService;
import com.aiops.user.SysUser;
import org.jitsi.impl.neomedia.codec.audio.silk.WeixinSilk;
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
                case "weixin_media" -> handleWeixin(owner, rawText, root.path("items"));
                // 兼容升级前已经入队的单个附件。
                case "weixin_image", "weixin_audio" -> handleWeixin(owner, rawText, json.createArrayNode().add(root));
                default -> new Prepared(rawText, List.of(), null);
            };
        } catch (BizException e) {
            return new Prepared(rawText, List.of(), e.getMessage());
        } catch (Exception e) {
            log.warn("处理消息网关媒体失败 provider={}：{}", account.provider(), e.getClass().getSimpleName());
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

    private Prepared handleWeixin(SysUser owner, String rawText, JsonNode files) throws Exception {
        String text = rawText == null || "[多媒体消息]".equals(rawText) || "[语音消息]".equals(rawText)
            ? "" : rawText.strip();
        if (!files.isArray() || files.isEmpty() || files.size() > 4)
            return new Prepared(null, List.of(), "请一次发送一条语音或最多四张图片。");
        List<String> images = new ArrayList<>();
        for (var file : files) {
            if ("weixin_image".equals(file.path("kind").asText(""))) {
                String image = toValidatedImageDataUrl(downloadWeixin(file, MAX_IMAGE_BYTES));
                if (image == null) return new Prepared(null, List.of(), "图片无法识别，请改发 PNG、JPG、WebP 或 GIF。");
                images.add(image);
            } else {
                if (files.size() != 1) return new Prepared(null, List.of(), "语音请单独发送。");
                String transcript = file.path("transcript").asText("").strip();
                if (transcript.isEmpty()) {
                    if (!llmConfig.isSpeechEnabled(owner.getId()))
                        return new Prepared(null, List.of(), "微信没有附带转写，请开启「模型设置 → 语音输入」或改发文字。");
                    byte[] audio = downloadWeixin(file, MAX_AUDIO_BYTES);
                    if (WeixinSilk.matches(audio)) audio = WeixinSilk.toWave(audio);
                    transcript = llmConfig.transcribeAudioForUser(owner.getId(), audio, "weixin-voice.wav");
                }
                if (transcript == null || transcript.isBlank())
                    return new Prepared(null, List.of(), "没有识别到语音，请改发文字。");
                text = text.isEmpty() ? transcript.strip() : text + "\n" + transcript.strip();
            }
        }
        // 转写和图片说明不能代替显式的审批、模式切换等控制指令。
        if (text.startsWith("/")) return new Prepared(null, List.of(), "斜杠指令请单独发送文字。");
        if (text.length() > 6000) return new Prepared(null, List.of(), "文字过长，请分段发送。");
        if (text.isEmpty()) text = "请分析这张截图/图片中的报错或系统状态，并给出排查建议。";
        return new Prepared(text, images, null);
    }

    private byte[] downloadWeixin(JsonNode file, long limit) throws Exception {
        URI uri = parseTrustedMediaUri("weixin", file.path("url").asText(""));
        if (uri == null) throw new BizException(400, "微信媒体地址无效，请重新发送或改发文字。");
        String hex = file.path("imageKey").asText("");
        String encoded = file.path("mediaKey").asText("");
        byte[] bytes = downloader.fetch(uri, Map.of(), limit + 16);
        if (!hex.isBlank() || !encoded.isBlank()) {
            // iLink 图片优先使用十六进制 aeskey，CDN 密钥可能是 Base64 编码的原始值或十六进制文本。
            byte[] key = hex.isBlank() ? Base64.getDecoder().decode(encoded) : java.util.HexFormat.of().parseHex(hex);
            if (hex.isBlank() && key.length == 32)
                key = java.util.HexFormat.of().parseHex(new String(key, StandardCharsets.US_ASCII));
            if (key.length != 16) throw new IOException("微信媒体密钥格式无效");
            var cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, "AES"));
            bytes = cipher.doFinal(bytes);
        }
        if (bytes.length == 0 || bytes.length > limit) throw new IOException("微信媒体大小无效");
        return bytes;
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
