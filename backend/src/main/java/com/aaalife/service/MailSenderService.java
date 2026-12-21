package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.TextUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.EmailPurpose;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

/**
 * 验证码邮件发送：
 * - SMTP_ENABLED=false：不发真实邮件，只把验证码打印到后端日志（仅本地联调，生产必须启用 SMTP）；
 * - SMTP_ENABLED=true：通过 Spring Mail 发送，失败抛 50000（调用方负责作废验证码）。
 *
 * <p>日志检索标记：{@code [AAALIFE_EMAIL_CODE]}，便于联调/自动化从日志中取码。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MailSenderService {

    private final AppProperties appProperties;
    private final ObjectProvider<JavaMailSender> mailSenderProvider;

    public void sendEmailCode(String to, EmailPurpose purpose, String code) {
        long ttlSeconds = Math.max(1, appProperties.email().codeTtlSeconds());
        if (!appProperties.email().smtpEnabled()) {
            // 本地联调：只写日志，不返回给客户端
            log.info("[AAALIFE_EMAIL_CODE] purpose={} email={} code={} expiresInSeconds={} (SMTP_ENABLED=false，仅本地日志)",
                    purpose.name(), to, code, ttlSeconds);
            return;
        }

        String purposeText = purpose == EmailPurpose.REGISTER ? "注册" : "重置密码";
        String from = TextUtils.trimToNull(appProperties.email().from());
        try {
            JavaMailSender sender = mailSenderProvider.getIfAvailable();
            if (sender == null) {
                throw new IllegalStateException("Spring Mail 未配置（请检查 MAIL_HOST 等 SMTP 配置）");
            }
            SimpleMailMessage message = new SimpleMailMessage();
            if (from != null) {
                message.setFrom(from);
            }
            message.setTo(to);
            message.setSubject("AAALife " + purposeText + "验证码");
            long minutes = Math.max(1, ttlSeconds / 60);
            message.setText("您好：\n\n"
                    + "您正在进行 AAALife " + purposeText + "操作，验证码为：" + code + "\n"
                    + "验证码 " + minutes + " 分钟内有效且仅可使用一次，请勿泄露给他人。\n"
                    + "如非本人操作，请忽略本邮件。\n");
            sender.send(message);
            log.info("验证码邮件已发送 purpose={} to={}", purpose.name(), maskEmail(to));
        } catch (Exception ex) {
            log.error("验证码邮件发送失败 purpose={} to={}: {}", purpose.name(), maskEmail(to), ex.toString());
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "验证码发送失败，请稍后重试");
        }
    }

    private String maskEmail(String email) {
        if (email == null) {
            return "";
        }
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
