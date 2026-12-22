package com.aaalife.service;

import com.aaalife.config.AppProperties;
import com.aaalife.dto.admin.AdminSystemVO;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.LocalDateTime;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 第 4 期逻辑单测：欢迎邮件/告警邮件的 SMTP 关闭跳过与发送失败 best-effort（不抛出）。
 * 不连接真实 SMTP（全部使用 Mockito mock 的 JavaMailSender）。
 */
class MailSenderServiceTest {

    private static final AdminSystemVO.Alert ALERT = new AdminSystemVO.Alert("storage", "WARNING", "存储空间不足",
            "存储空间已使用 82.0%（阈值 80%），剩余 10.00 GiB。请及时清理无用素材或扩容磁盘。",
            82.0, 80.0, 10L * 1024 * 1024 * 1024);

    private static AppProperties props(boolean smtpEnabled) {
        AppProperties properties = mock(AppProperties.class);
        when(properties.email()).thenReturn(new AppProperties.Email(smtpEnabled, "noreply@example.com",
                600, 60, 5, "1272183319@qq.com"));
        return properties;
    }

    @Test
    @SuppressWarnings("unchecked")
    void smtpDisabled_skipsWelcomeAndAlert_noMailSenderAccess() {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        MailSenderService service = new MailSenderService(props(false), provider);
        assertDoesNotThrow(() -> service.sendWelcomeEmail("new@example.com", "alice", "小半"));
        assertFalse(service.sendAlertEmail("alert@example.com", ALERT, LocalDateTime.of(2026, 12, 22, 16, 40)));
        verifyNoInteractions(provider);
    }

    @Test
    @SuppressWarnings("unchecked")
    void welcomeEmail_success_buildsHtmlAlternativeMailWithSubject() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mime);
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        MailSenderService service = new MailSenderService(props(true), provider);

        service.sendWelcomeEmail("new@example.com", "alice", "小半");

        verify(sender).send(mime);
        assertEquals("欢迎来到半亩 · 一封写给你的小信", mime.getSubject());
        // Jakarta Mail 的 Content-Type 头在 saveChanges() 后才更新（真实 JavaMailSender 发送前会调用）
        mime.saveChanges();
        assertTrue(mime.getContentType() != null && mime.getContentType().toLowerCase().startsWith("multipart/"),
                "应为 HTML+纯文本 multipart 邮件，实际 content-type=" + mime.getContentType());
        assertTrue(mime.getContent() instanceof jakarta.mail.Multipart, "应为 multipart 内容（HTML + 纯文本备用）");
    }

    @Test
    @SuppressWarnings("unchecked")
    void welcomeEmail_smtpFailure_isSwallowed_bestEffort() {
        JavaMailSender sender = mock(JavaMailSender.class);
        MimeMessage mime = new MimeMessage(Session.getInstance(new Properties()));
        when(sender.createMimeMessage()).thenReturn(mime);
        doThrow(new MailSendException("smtp down")).when(sender).send(any(MimeMessage.class));
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        MailSenderService service = new MailSenderService(props(true), provider);

        assertDoesNotThrow(() -> service.sendWelcomeEmail("new@example.com", "alice", "小半"),
                "欢迎邮件失败绝不能向注册流程抛出");
        verify(sender).send(mime);
    }

    @Test
    @SuppressWarnings("unchecked")
    void welcomeEmail_whenSenderUnavailable_isSwallowed() {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        MailSenderService service = new MailSenderService(props(true), provider);
        assertDoesNotThrow(() -> service.sendWelcomeEmail("new@example.com", "alice", "小半"));
        verify(provider).getIfAvailable();
    }

    @Test
    @SuppressWarnings("unchecked")
    void alertEmail_success_containsSubjectBodyAndReturnsTrue() {
        JavaMailSender sender = mock(JavaMailSender.class);
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        MailSenderService service = new MailSenderService(props(true), provider);

        boolean sent = service.sendAlertEmail("alert@example.com", ALERT, LocalDateTime.of(2026, 12, 22, 16, 40));
        assertTrue(sent);
        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captor.capture());
        SimpleMailMessage message = captor.getValue();
        assertEquals("[半亩告警] 存储空间不足（WARNING）", message.getSubject());
        assertTrue(message.getText().contains("当前使用率：82.0%"));
        assertTrue(message.getText().contains("告警阈值：80%"));
        assertTrue(message.getText().contains("检测时间：2026-12-22 16:40:00"));
        assertTrue(message.getText().contains("建议："));
        assertEquals("alert@example.com", message.getTo()[0]);
    }

    @Test
    @SuppressWarnings("unchecked")
    void alertEmail_smtpFailure_returnsFalseAndDoesNotThrow() {
        JavaMailSender sender = mock(JavaMailSender.class);
        doThrow(new MailSendException("smtp down")).when(sender).send(any(SimpleMailMessage.class));
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        MailSenderService service = new MailSenderService(props(true), provider);

        boolean sent = assertDoesNotThrow(
                () -> service.sendAlertEmail("alert@example.com", ALERT, LocalDateTime.of(2026, 12, 22, 16, 40)));
        assertFalse(sent, "发送失败返回 false，调用方不记录冷却、下轮重试");
        verify(sender).send(any(SimpleMailMessage.class));
    }
}
