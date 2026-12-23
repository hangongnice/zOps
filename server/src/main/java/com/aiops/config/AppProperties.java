package com.aiops.config;

import lombok.Getter;
import lombok.Setter;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** 全项目的配置项，按 aiops.* 前缀分组绑定。 */
@ConfigurationProperties(prefix = "aiops")
public class AppProperties {

    @Getter @Setter
    private Credential credential = new Credential();
    @Getter @Setter
    private Jwt jwt = new Jwt();
    @Getter @Setter
    private Llm llm = new Llm();
    @Getter @Setter
    private Agent agent = new Agent();

    /** 嵌套配置对象由绑定器填充后，再让 Agent 检查一次刹车是否全关。 */
    @PostConstruct
    void init() {
        agent.warnIfAllBrakesOff();
    }

    /** 加密主机密码所用的密钥配置。 */
    public static class Credential {
        @Getter @Setter
        private String key = "dev-credential-key-32-bytes-long!!";
    }

    /** 登录凭证的签名密钥与有效期配置。 */
    public static class Jwt {
        @Getter @Setter
        private String secret = "change-me";
        @Getter @Setter
        private Duration ttl = Duration.ofHours(8);
    }

    /** 调用大模型的默认参数（超时、温度、上下文窗口等）。 */
    public static class Llm {
        @Getter @Setter
        private String provider = "minimax";
        @Getter @Setter
        private String customBaseUrl;
        @Getter @Setter
        private String model;
        @Getter @Setter
        private int timeoutSeconds = 60;
        @Getter @Setter
        private double temperature = 0.1;
        @Getter @Setter
        private int maxTokens = 4096;
        @Getter @Setter
        private int contextWindow = 128000;

        /** 开发环境允许 http/回环（本地 Ollama）；生产默认 false，强制 https。 */
        @Getter @Setter
        private boolean allowInsecureBaseUrl = false;
    }

    /** Agent 的刹车配置（最大轮次、总时长、上下文条数、并发排查数）。 */
    public static class Agent {
        private static final Logger log = LoggerFactory.getLogger(Agent.class);
        @Getter @Setter
        private int maxRounds = 32;
        @Getter @Setter
        private int maxTotalSeconds = 1800;
        @Getter @Setter
        private int maxHistoryMessages = 60;
        @Getter @Setter
        private int maxConcurrentRuns = 8;
        // 审批等待超时秒数：默认 300 = 5 分钟，与整改前硬编码的行为一致。
        // 提成配置项是为了让「超时按拒绝处理」这条路径可测，生产值不该动。
        @Getter @Setter
        private int approvalTimeoutSeconds = 300;

        public boolean isRoundsUnlimited() {
            return maxRounds <= 0;
        }

        public boolean isDurationUnlimited() {
            return maxTotalSeconds <= 0;
        }

        void warnIfAllBrakesOff() {
            if (isRoundsUnlimited() && isDurationUnlimited()) {
                log.warn("Agent 的轮次与时长上限都被关闭了（max-rounds={}、max-total-seconds={}）——"
                        + "排查将不受这两道约束，只由上下文条数上限与重复命令检测兜底。"
                        + "如果这不是有意为之，请设置 aiops.agent.max-rounds / max-total-seconds。",
                    maxRounds, maxTotalSeconds);
            }
        }

        public boolean isConcurrencyUnlimited() {
            return maxConcurrentRuns <= 0;
        }
    }
}
