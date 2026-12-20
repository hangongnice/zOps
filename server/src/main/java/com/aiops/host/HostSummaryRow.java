package com.aiops.host;

import java.time.Instant;

/** 监控摘要只读主机状态和展示信息，无需加载凭据。 */
public record HostSummaryRow(Long id, String name, String host, Integer port, String status,
                             String osDesc, Instant lastCheckAt) {}
