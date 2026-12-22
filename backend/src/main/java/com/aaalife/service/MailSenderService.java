package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.TextUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.EmailPurpose;
import com.aaalife.dto.admin.AdminSystemVO;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 邮件发送（验证码 + 第 4 期欢迎邮件 + 资源告警邮件）：
 * - SMTP_ENABLED=false：不发真实邮件，只把验证码打印到后端日志（仅本地联调，生产必须启用 SMTP）；
 * - SMTP_ENABLED=true：通过 Spring Mail 发送，失败抛 50000（调用方负责作废验证码）。
 * - 第 4 期欢迎邮件/告警邮件均为 best-effort：发送失败只 log warning，绝不抛出影响注册/告警调度。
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
            message.setSubject("半亩 " + purposeText + "验证码");
            long minutes = Math.max(1, ttlSeconds / 60);
            message.setText("您好：\n\n"
                    + "您正在进行 半亩 " + purposeText + "操作，验证码为：" + code + "\n"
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

    // ------------------------------------------------------------------ 第 4 期：注册欢迎邮件（best-effort）

    /**
     * 注册成功后的欢迎邮件（HTML + 纯文本备用；MimeMessageHelper，UTF-8）。
     * SMTP_ENABLED=false 时直接跳过（只记日志，不发真实邮件）；任何失败只 log warning，不抛出。
     * 调用方（AuthService）在事务 afterCommit 中调用，保证注册成功不受邮件影响。
     */
    public void sendWelcomeEmail(String to, String username, String nickname) {
        if (!appProperties.email().smtpEnabled()) {
            log.info("[AAALIFE_WELCOME_EMAIL] 跳过（SMTP_ENABLED=false） to={} username={}",
                    maskEmail(to), username);
            return;
        }
        try {
            JavaMailSender sender = mailSenderProvider.getIfAvailable();
            if (sender == null) {
                throw new IllegalStateException("Spring Mail 未配置（请检查 MAIL_HOST 等 SMTP 配置）");
            }
            String from = TextUtils.trimToNull(appProperties.email().from());
            String feedbackEmail = appProperties.email().feedbackEmail();
            MimeMessage mimeMessage = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");
            if (from != null) {
                helper.setFrom(from);
            }
            helper.setTo(to);
            helper.setSubject(WelcomeEmailComposer.subject());
            helper.setText(WelcomeEmailComposer.text(username, nickname, feedbackEmail),
                    WelcomeEmailComposer.html(username, nickname, feedbackEmail));
            sender.send(mimeMessage);
            log.info("[AAALIFE_WELCOME_EMAIL] 欢迎邮件已发送 to={} username={}", maskEmail(to), username);
        } catch (Exception ex) {
            log.warn("[AAALIFE_WELCOME_EMAIL] 欢迎邮件发送失败（不影响注册成功） to={} username={}: {}",
                    maskEmail(to), username, ex.toString());
        }
    }

    // ------------------------------------------------------------------ 第 4 期：资源告警邮件（best-effort）

    /**
     * 发送单条存储/流量告警邮件；成功返回 true（调用方据此记录冷却），失败/跳过返回 false，绝不抛出。
     * SMTP_ENABLED=false 时不发信。
     */
    public boolean sendAlertEmail(String to, AdminSystemVO.Alert alert, LocalDateTime detectedAt) {
        if (!appProperties.email().smtpEnabled()) {
            return false;
        }
        String recipient = TextUtils.trimToNull(to);
        if (recipient == null || alert == null) {
            log.warn("[AAALIFE_ALERT_EMAIL] 缺少收件人或告警内容，跳过发送 key={}",
                    alert == null ? null : alert.key());
            return false;
        }
        try {
            JavaMailSender sender = mailSenderProvider.getIfAvailable();
            if (sender == null) {
                throw new IllegalStateException("Spring Mail 未配置（请检查 MAIL_HOST 等 SMTP 配置）");
            }
            String from = TextUtils.trimToNull(appProperties.email().from());
            SimpleMailMessage message = new SimpleMailMessage();
            if (from != null) {
                message.setFrom(from);
            }
            message.setTo(recipient);
            message.setSubject(SystemAlertRules.alertSubject(alert));
            message.setText(SystemAlertRules.buildAlertText(alert, detectedAt));
            sender.send(message);
            log.info("[AAALIFE_ALERT_EMAIL] 资源告警邮件已发送 key={} level={} to={}",
                    alert.key(), alert.level(), maskEmail(recipient));
            return true;
        } catch (Exception ex) {
            log.warn("[AAALIFE_ALERT_EMAIL] 资源告警邮件发送失败 key={} level={} to={}: {}",
                    alert.key(), alert.level(), maskEmail(recipient), ex.toString());
            return false;
        }
    }
}
