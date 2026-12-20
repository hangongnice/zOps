package com.aiops.llm;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DeepSeekSpeechTest {
    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://api.deepseek.com");
    private final MockRestServiceServer upstream = MockRestServiceServer.bindTo(builder).build();
    private final RestClient client = builder.build();
    private final MockMultipartFile file = new MockMultipartFile("file", "speech.wav", "audio/wav", new byte[]{1, 2});

    @Test
    void postsMultipartAndReturnsOnlyRecognizedText() {
        upstream.expect(requestTo("https://api.deepseek.com/v1/tools/asr")).andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer test-key"))
            .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"file\"; filename=\"speech.wav\"")))
            .andRespond(withSuccess("{\"text\":\"  检查磁盘  \"}", MediaType.APPLICATION_JSON));
        assertEquals("检查磁盘", DeepSeekSpeech.transcribe(file, "test-key", client));
        upstream.verify();
    }

    @Test
    void translatesProviderAuthFailure() {
        upstream.expect(requestTo("https://api.deepseek.com/v1/tools/asr")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        assertTrue(assertThrows(BizException.class, () -> DeepSeekSpeech.transcribe(file, "test-key", client))
            .getMessage().contains("DeepSeek Key"));
        upstream.verify();
    }
}
