package com.aaalife.service;

import com.aaalife.config.AppProperties;
import com.aaalife.domain.EmailPurpose;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.domain.UserRefreshToken;
import com.aaalife.dto.auth.AuthSession;
import com.aaalife.dto.auth.RegisterRequest;
import com.aaalife.dto.user.UserPrivateVO;
import com.aaalife.mapper.UserMapper;
import com.aaalife.mapper.UserRefreshTokenMapper;
import com.aaalife.security.GeneratedTokens;
import com.aaalife.security.JwtService;
import com.aaalife.security.PasswordService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 第 4 期逻辑单测：注册成功后才发欢迎邮件；afterCommit 发送；SMTP 失败不影响注册成功。
 * 不启动 Spring 容器、不连数据库/SMTP（全部 Mockito mock）。
 */
class AuthServiceWelcomeEmailTest {

    private UserMapper userMapper;
    private UserRefreshTokenMapper refreshTokenMapper;
    private EmailCodeService emailCodeService;
    private MailSenderService mailSenderService;
    private JwtService jwtService;
    private PasswordService passwordService;
    private UserAssembler userAssembler;
    private AppProperties appProperties;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        refreshTokenMapper = mock(UserRefreshTokenMapper.class);
        emailCodeService = mock(EmailCodeService.class);
        mailSenderService = mock(MailSenderService.class);
        jwtService = mock(JwtService.class);
        passwordService = mock(PasswordService.class);
        userAssembler = mock(UserAssembler.class);
        appProperties = mock(AppProperties.class);

        when(appProperties.admin()).thenReturn(new AppProperties.Admin("admin", "pw", "管理员", "admin@example.com"));
        when(userMapper.existsByUsername("newuser")).thenReturn(false);
        when(userMapper.existsByEmail("new@example.com")).thenReturn(false);
        when(passwordService.hash(anyString())).thenReturn("bcrypt-hash");
        doAnswer(invocation -> {
            User user = invocation.getArgument(0);
            user.setId(42L);
            return 1;
        }).when(userMapper).insert(any(User.class));
        when(jwtService.generate(eq(42L), eq("newuser"), eq(Role.USER), anyInt()))
                .thenReturn(new GeneratedTokens("access-token", "refresh-token", 1800,
                        LocalDateTime.now().plusDays(7), LocalDateTime.now()));
        when(refreshTokenMapper.insert(any(UserRefreshToken.class))).thenReturn(1);
        when(userAssembler.toPrivateVO(any(User.class))).thenReturn(new UserPrivateVO(42L, "newuser", "小半",
                "new@example.com", "", null, Role.USER, LocalDateTime.now(), "/u/newuser"));
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private AuthService service() {
        return new AuthService(userMapper, refreshTokenMapper, emailCodeService, mailSenderService,
                jwtService, passwordService, userAssembler, appProperties);
    }

    private RegisterRequest request() {
        RegisterRequest request = new RegisterRequest();
        request.setUsername("newuser");
        request.setNickname("小半");
        request.setEmail("new@example.com");
        request.setPassword("Password123");
        request.setEmailCode("123456");
        return request;
    }

    @Test
    void register_callsWelcomeEmailAfterUserInsert_withRecipientUsernameNickname() {
        AuthSession session = service().register(request());
        assertNotNull(session);
        InOrder order = inOrder(userMapper, mailSenderService);
        order.verify(userMapper).insert(any(User.class));
        order.verify(mailSenderService).sendWelcomeEmail("new@example.com", "newuser", "小半");
        verify(emailCodeService).verifyAndConsume(eq("new@example.com"), eq(EmailPurpose.REGISTER), eq("123456"));
    }

    @Test
    void register_stillSucceeds_whenWelcomeEmailThrows() {
        doThrow(new RuntimeException("SMTP down")).when(mailSenderService)
                .sendWelcomeEmail(anyString(), anyString(), anyString());
        AuthSession session = assertDoesNotThrow(() -> service().register(request()),
                "欢迎邮件异常绝不能影响注册成功");
        assertNotNull(session);
        verify(userMapper).insert(any(User.class));
        verify(mailSenderService).sendWelcomeEmail("new@example.com", "newuser", "小半");
    }

    @Test
    void register_inActiveTransaction_defersWelcomeUntilAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            AuthSession session = service().register(request());
            assertNotNull(session);
            verifyNoInteractions(mailSenderService); // 提交前不发信
            List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1, synchronizations.size());
            synchronizations.forEach(TransactionSynchronization::afterCommit);
            verify(mailSenderService).sendWelcomeEmail("new@example.com", "newuser", "小半");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void register_afterCommitWelcomeFailure_isSwallowed() {
        doThrow(new RuntimeException("SMTP timeout")).when(mailSenderService)
                .sendWelcomeEmail(anyString(), anyString(), anyString());
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service().register(request());
            List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
            assertDoesNotThrow(() -> synchronizations.forEach(TransactionSynchronization::afterCommit),
                    "afterCommit 中的欢迎邮件异常必须被吞掉");
            verify(mailSenderService).sendWelcomeEmail("new@example.com", "newuser", "小半");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void register_validationFailure_doesNotSendWelcomeEmail() {
        RegisterRequest request = request();
        request.setUsername("me"); // 保留词
        assertDoesNotThrow(() -> {
            try {
                service().register(request);
            } catch (RuntimeException expected) {
                // 业务校验失败（40001）
            }
        });
        verify(userMapper, never()).insert(any(User.class));
        verify(mailSenderService, never()).sendWelcomeEmail(anyString(), anyString(), anyString());
    }
}
