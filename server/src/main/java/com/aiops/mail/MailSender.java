package com.aiops.mail;

import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

import java.util.Properties;

/** 按运行时配置创建发信客户端并发送纯文本邮件。 */
@Component
public class MailSender {

    private static final int TIMEOUT_MS = 10_000;

    /**
     * 同步发送。失败向上抛，由调用方决定记日志还是提示用户。
     *
     * <p>不复用 Spring 的自动配置 MailSender：SMTP 参数存在数据库里，
     * 管理员改了要立刻生效，不能等到重启。
     */
    public void send(MailConfiguration cfg, String to, String subject, String body) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(cfg.host());
        sender.setPort(cfg.port() <= 0 ? 465 : cfg.port());
        sender.setUsername(cfg.fromAddress());
        sender.setPassword(cfg.secret());
        sender.setDefaultEncoding("UTF-8");

        Properties props = sender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.ssl.checkserveridentity", "true");
        props.put("mail.smtp.connectiontimeout", String.valueOf(TIMEOUT_MS));
        props.put("mail.smtp.timeout", String.valueOf(TIMEOUT_MS));
        props.put("mail.smtp.writetimeout", String.valueOf(TIMEOUT_MS));

        String ssl = cfg.ssl() == null ? "" : cfg.ssl().trim().toUpperCase();
        if ("SSL".equals(ssl)) {
            props.put("mail.smtp.ssl.enable", "true");
        } else if ("STARTTLS".equals(ssl)) {
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.starttls.required", "true");
        }

        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(cfg.fromAddress());
        msg.setTo(to);
        msg.setSubject(subject);
        msg.setText(body);
        sender.send(msg);
    }
}
