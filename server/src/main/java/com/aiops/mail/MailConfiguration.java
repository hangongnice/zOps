package com.aiops.mail;

/** 一次发送所需的 SMTP 配置快照（已解密）。 */
public record MailConfiguration(String host, int port, String ssl,
                                String fromAddress, String secret,
                                String defaultRecipient) {

    /** 四项关键配置齐全才允许发送。 */
    public boolean complete() {
        return host != null && !host.isBlank()
            && fromAddress != null && !fromAddress.isBlank()
            && secret != null && !secret.isBlank();
    }
}
