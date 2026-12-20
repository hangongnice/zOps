package com.aiops.agent;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 图片附件的服务端校验：只认真实图片，防止把 HTML / 脚本 / SVG 改名成 .png 混进来。
 *
 * <p>前端的扩展名白名单只是第一道；请求可以被绕过，所以文件头必须由后端再验一次。
 */
class AgentControllerImageValidationTest {

    private static String dataUrl(String mime, byte[] body) {
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(body);
    }

    private static String disguised(String mime, String content) {
        return dataUrl(mime, content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void realImagesPass() {
        assertDoesNotThrow(() -> AgentRunService.validateImages(List.of(
            dataUrl("image/png", new byte[]{
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13}),
            dataUrl("image/jpeg", new byte[]{
                (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0}),
            dataUrl("image/gif", "GIF89a".getBytes(StandardCharsets.US_ASCII)),
            dataUrl("image/webp", new byte[]{
                'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'})
        )));
    }

    @Test
    void htmlRenamedToPngIsRejected() {
        assertThrows(BizException.class, () -> AgentRunService.validateImages(List.of(
            disguised("image/png", "<html><script>alert(1)</script></html>"))));
    }

    @Test
    void svgIsRejectedEvenThoughItIsAnImage() {
        assertThrows(BizException.class, () -> AgentRunService.validateImages(List.of(
            disguised("image/svg+xml", "<svg onload=\"alert(1)\"></svg>"))));
    }

    @Test
    void nonImageDataUrlIsRejected() {
        assertThrows(BizException.class, () -> AgentRunService.validateImages(List.of(
            disguised("text/html", "<script>alert(1)</script>"))));
    }

    @Test
    void remoteUrlIsRejected() {
        assertThrows(BizException.class, () -> AgentRunService.validateImages(List.of(
            "https://example.com/a.png")));
    }

    @Test
    void emptyImageIsRejected() {
        assertThrows(BizException.class, () -> AgentRunService.validateImages(List.of("")));
    }
}
