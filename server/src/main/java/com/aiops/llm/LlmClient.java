package com.aiops.llm;

import lombok.Getter;

import java.util.List;
/** 调用大模型的接口，把具体厂商的差异挡在外面。 */
public interface LlmClient {
    List<String> listModels();

    String chat(List<ChatMessage> messages);

    class ChatMessage {
        @Getter
        private final String role;
        @Getter
        private final String content;

        public ChatMessage(String role, String content) {
            this.role = role;
            this.content = content;
        }

        public static ChatMessage system(String content) {
            return new ChatMessage("system", content);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage("user", content);
        }

        public static ChatMessage assistant(String content) {
            return new ChatMessage("assistant", content);
        }

        @Override
        public String toString() {
            return "ChatMessage{role=" + role + ", content=" + content + "}";
        }
    }

    /** 调用大模型失败的异常，区分「可重试」「不可重试」「输出没按约定格式」三类。 */
    class LlmException extends RuntimeException {
        public enum Kind {
            TRANSIENT,
            PERMANENT,
            UNPARSEABLE
        }

        @Getter
        private final Kind kind;
        @Getter
        private final int statusCode;

        public LlmException(Kind kind, String message, int statusCode, Throwable cause) {
            super(message, cause);
            this.kind = kind;
            this.statusCode = statusCode;
        }

        public LlmException(Kind kind, String message) {
            this(kind, message, -1, null);
        }

        public String friendlyMessage() {
            String text;
            switch (kind) {
                case TRANSIENT:
                    if (statusCode == 429) text = "模型请求被限流（HTTP 429），请稍后重试。" + getMessage();
                    else if (statusCode >= 500) text = "模型服务异常（HTTP " + statusCode + "）" + getMessage();
                    else text = "调用模型超时或网络中断：" + getMessage();
                    break;
                case PERMANENT:
                    // 本地拒绝（额度、限流、配置缺失）没有 HTTP 状态码，直接把原始提示给用户
                    if (statusCode < 0 || statusCode == 200) {
                        text = getMessage();
                        break;
                    }
                    switch (statusCode) {
                        case 401:
                            text = "模型 API Key 无效或已过期，请检查系统设置里的 Key";
                            break;
                        case 402:
                            text = "账户余额不足";
                            break;
                        case 403:
                            text = "访问被拒绝（HTTP 403）" + getMessage();
                            break;
                        case 404:
                            text = "找不到接口或模型（HTTP 404）" + getMessage();
                            break;
                        case 429:
                            text = "模型账户额度已用尽，请充值或更换 API Key：" + getMessage();
                            break;
                        default:
                            text = "调用模型失败（HTTP " + statusCode + "）：" + getMessage();
                    }
                    break;
                case UNPARSEABLE:
                    text = "模型输出不符合约定的格式：" + getMessage();
                    break;
                default:
                    text = getMessage();
            }
            return text;
        }
    }
}
