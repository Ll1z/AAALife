package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.EmailNormalizer;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.FieldErrorCollector;
import com.aaalife.common.TextUtils;
import com.aaalife.common.TimeUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.EmailPurpose;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.domain.UserRefreshToken;
import com.aaalife.dto.auth.AuthSession;
import com.aaalife.dto.auth.ChangePasswordRequest;
import com.aaalife.dto.auth.EmailCodeRequest;
import com.aaalife.dto.auth.EmailCodeResponse;
import com.aaalife.dto.auth.LoginRequest;
import com.aaalife.dto.auth.RegisterRequest;
import com.aaalife.dto.auth.ResetPasswordRequest;
import com.aaalife.mapper.UserMapper;
import com.aaalife.mapper.UserRefreshTokenMapper;
import com.aaalife.security.GeneratedTokens;
import com.aaalife.security.JwtService;
import com.aaalife.security.JwtValidationException;
import com.aaalife.security.LoginUser;
import com.aaalife.security.ParsedToken;
import com.aaalife.security.PasswordService;
import com.aaalife.security.TokenHasher;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 认证核心服务：邮箱验证码、注册、登录、刷新轮换、退出、改密、重置密码。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    /** 契约保留词（docs/02 §2.2）+ undefined/null；另加配置的 ADMIN_USERNAME（防止与管理员冲突）。 */
    private static final Set<String> RESERVED_USERNAMES = Set.of(
            "me", "admin", "administrator", "root", "system", "null", "undefined");

    private final UserMapper userMapper;
    private final UserRefreshTokenMapper refreshTokenMapper;
    private final EmailCodeService emailCodeService;
    private final MailSenderService mailSenderService;
    private final JwtService jwtService;
    private final PasswordService passwordService;
    private final UserAssembler userAssembler;
    private final AppProperties appProperties;

    /** 不存在的用户名也做一次 BCrypt 校验，降低用户名枚举的时序差异。 */
    private String dummyPasswordHash;

    @PostConstruct
    void initDummyHash() {
        this.dummyPasswordHash = passwordService.hash(UUID.randomUUID().toString());
    }

    // ------------------------------------------------------------------ 邮箱验证码

    /**
     * 发送邮箱验证码。
     * REGISTER：邮箱已注册（含管理员邮箱）→ 40901。
     * RESET_PASSWORD：未注册/管理员邮箱返回完全相同的成功响应但不发信（防枚举）；
     * 同时仍落一条“影子码”以保持 60 秒冷却行为一致，避免通过 429 差异枚举邮箱。
     */
    public EmailCodeResponse requestEmailCode(EmailCodeRequest request) {
        EmailPurpose purpose = EmailPurpose.valueOf(request.getPurpose());
        String requestedEmail = normalizeEmail(request.getEmail());
        String boundEmail;
        boolean deliverable;

        if (purpose == EmailPurpose.REGISTER) {
            if (userMapper.existsByEmail(requestedEmail)) {
                throw new BusinessException(ErrorCode.EMAIL_TAKEN);
            }
            boundEmail = requestedEmail;
            deliverable = true;
        } else {
            // H-01：按规范化邮箱在 utf8mb4_bin 列上精确查找 USER（á ≠ a、ä ≠ a、ß ≠ ss、重音域名不命中）
            User user = userMapper.selectByEmailAndRole(requestedEmail, Role.USER);
            boolean found = user != null && user.getEmail() != null && !user.getEmail().isBlank();
            if (found) {
                // 关键：RESET 的验证码记录 / 发信目标 / 冷却一律绑定数据库中的 user.getEmail()，
                // 绝不使用请求方提交的地址；等价重音/兼容字符变体在 binary 列上查不到用户，走影子码分支。
                boundEmail = user.getEmail();
                deliverable = true;
            } else {
                // 未注册 / 管理员 / 等价变体：影子码绑定规范化后的“请求地址”，不会命中任何账号，也不发信
                boundEmail = requestedEmail;
                deliverable = false;
            }
        }

        EmailCodeService.IssuedCode issued = emailCodeService.issue(boundEmail, purpose);

        if (!deliverable) {
            log.info("重置密码验证码请求：邮箱未注册或为管理员，按防枚举策略返回相同成功响应且不发送邮件 email={}",
                    maskEmail(boundEmail));
            return new EmailCodeResponse(issued.expiresInSeconds(), issued.cooldownSeconds());
        }

        try {
            mailSenderService.sendEmailCode(boundEmail, purpose, issued.code());
        } catch (RuntimeException ex) {
            // SMTP 发送失败：作废刚生成的验证码并返回 500
            emailCodeService.invalidate(issued.id());
            if (ex instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "验证码发送失败，请稍后重试");
        }
        return new EmailCodeResponse(issued.expiresInSeconds(), issued.cooldownSeconds());
    }

    // ------------------------------------------------------------------ 注册

    /**
     * 注册：先查重（用户名 40900 / 邮箱 40901）→ 再验 REGISTER 验证码（40010）→ 创建 USER → 自动登录。
     */
    @Transactional
    public AuthSession register(RegisterRequest request) {
        // 保留注册时的字母大小写（仅去首尾空白）；唯一性与登录匹配由 username 列
        // utf8mb4_0900_ai_ci 的大小写不敏感排序规则保证，因此 Alice 与 alice 视为同一用户名。
        String username = request.getUsername().trim();
        String email = normalizeEmail(request.getEmail());
        String nickname = request.getNickname().strip();

        FieldErrorCollector errors = new FieldErrorCollector();
        int nicknameLength = TextUtils.length(nickname);
        if (nicknameLength < 1 || nicknameLength > 30) {
            errors.add("nickname", "昵称长度需为 1-30 个字符");
        }
        if (isReservedUsername(username)) {
            errors.add("username", "该用户名为系统保留词，不可注册");
        }
        errors.throwIfAny();

        // 先查重，再验码（文档字面要求）
        if (userMapper.existsByUsername(username)) {
            throw new BusinessException(ErrorCode.USERNAME_TAKEN);
        }
        if (userMapper.existsByEmail(email)) {
            throw new BusinessException(ErrorCode.EMAIL_TAKEN);
        }

        emailCodeService.verifyAndConsume(email, EmailPurpose.REGISTER, request.getEmailCode());

        LocalDateTime now = TimeUtils.now();
        User user = new User();
        user.setUsername(username);
        user.setNickname(nickname);
        user.setEmail(email);
        user.setPasswordHash(passwordService.hash(request.getPassword()));
        user.setEmailVerifiedAt(now);
        user.setAvatarPath(null);
        user.setBio("");
        user.setRole(Role.USER);
        user.setTokenVersion(0);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);

        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            // 并发注册兜底：唯一索引冲突时按实际占用字段映射 40900/40901
            if (userMapper.existsByUsername(username)) {
                throw new BusinessException(ErrorCode.USERNAME_TAKEN);
            }
            if (userMapper.existsByEmail(email)) {
                throw new BusinessException(ErrorCode.EMAIL_TAKEN);
            }
            throw new BusinessException(ErrorCode.USERNAME_TAKEN);
        }

        log.info("新用户注册成功 id={} username={}", user.getId(), user.getUsername());
        // 第 4 期：注册成功后的欢迎邮件（best-effort）。在事务提交后发送，失败只 log，绝不影响注册结果。
        scheduleWelcomeEmail(user);
        return issueSession(user);
    }

    // ------------------------------------------------------------------ 登录

    public AuthSession login(LoginRequest request) {
        // 登录查询不改变输入大小写；username 列为 utf8mb4_0900_ai_ci，按大小写不敏感匹配。
        String username = request.getUsername().trim();
        User user = userMapper.selectByUsername(username);
        if (user == null) {
            passwordService.matches(request.getPassword(), dummyPasswordHash);
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }
        if (!passwordService.matches(request.getPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }
        if (user.getRole() == Role.ADMIN) {
            // 先验密码再拒绝，避免未认证者仅凭空用户名探测管理员身份
            throw new BusinessException(ErrorCode.ADMIN_LOGIN_FORBIDDEN, "管理员账号请使用后台登录入口（第 3 期开放）");
        }
        return issueSession(user);
    }

    // ------------------------------------------------------------------ 刷新（轮换）

    /**
     * 刷新：校验 Refresh JWT 签名/类型/过期 + 数据库摘要未撤销未过期 → 撤销旧记录 → 签发新 Access + Refresh。
     * 任何失败统一 40103（Controller 负责清除 Cookie）。
     */
    @Transactional
    public AuthSession refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw refreshInvalid();
        }
        ParsedToken parsed;
        try {
            parsed = jwtService.parseRefreshToken(rawRefreshToken);
        } catch (JwtValidationException ex) {
            throw refreshInvalid();
        }

        String tokenHash = TokenHasher.sha256Hex(rawRefreshToken);
        // FOR UPDATE 行锁：并发使用同一个 Refresh Token 时只有一个请求能轮换成功
        UserRefreshToken row = refreshTokenMapper.selectByHashForUpdate(tokenHash);
        LocalDateTime now = TimeUtils.now();
        if (row == null || row.getRevokedAt() != null
                || row.getExpiresAt() == null || !row.getExpiresAt().isAfter(now)) {
            throw refreshInvalid();
        }
        if (!Objects.equals(row.getUserId(), parsed.userId())) {
            throw refreshInvalid();
        }

        User user = userMapper.selectById(row.getUserId());
        // 管理员 Refresh 不在第 1 期范围；用户已被删除也视为失效
        if (user == null || user.getRole() != Role.USER) {
            throw refreshInvalid();
        }

        int revoked = refreshTokenMapper.revokeById(row.getId(), now);
        if (revoked != 1) {
            throw refreshInvalid();
        }
        return issueSession(user);
    }

    // ------------------------------------------------------------------ 退出（幂等）

    /**
     * 退出（M-02）：
     * - 仅当 Cookie 中存在“当前仍有效”的 Refresh 记录时：在同一事务内撤销该记录并原子递增
     *   user.token_version，使该用户所有旧 Access 立即 40102；
     * - 其他会话的 Refresh 仍有效，刷新时按最新 token_version 签发新 Access，从而恢复访问；
     * - 缺失/无效/过期/已撤销的 Refresh 仍返回幂等成功，且不递增版本
     *   （避免重放旧 Cookie 误伤已恢复的新会话）。
     */
    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        ParsedToken parsed;
        try {
            parsed = jwtService.parseRefreshToken(rawRefreshToken);
        } catch (JwtValidationException ex) {
            return;
        }
        String tokenHash = TokenHasher.sha256Hex(rawRefreshToken);
        // FOR UPDATE：与并发重复 logout 串行化，保证同一个有效 Refresh 只会递增一次 token_version
        UserRefreshToken row = refreshTokenMapper.selectByHashForUpdate(tokenHash);
        if (row == null || row.getRevokedAt() != null || !Objects.equals(row.getUserId(), parsed.userId())) {
            return;
        }
        LocalDateTime now = TimeUtils.now();
        int revoked = refreshTokenMapper.revokeById(row.getId(), now);
        if (revoked == 1) {
            userMapper.incrementTokenVersion(row.getUserId());
            log.info("用户退出登录：已撤销当前 Refresh Token 并递增 token_version userId={}", row.getUserId());
        }
    }

    // ------------------------------------------------------------------ 修改密码

    @Transactional
    public void changePassword(LoginUser current, ChangePasswordRequest request) {
        User user = userMapper.selectById(current.id());
        if (user == null || user.getRole() != Role.USER) {
            throw new BusinessException(ErrorCode.ACCESS_TOKEN_INVALID, "登录凭证无效");
        }
        if (!passwordService.matches(request.getOldPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.OLD_PASSWORD_INCORRECT);
        }
        if (passwordService.matches(request.getNewPassword(), user.getPasswordHash())) {
            throw BusinessException.validation("newPassword", "新密码不能与旧密码相同");
        }

        LocalDateTime now = TimeUtils.now();
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, user.getId())
                .set(User::getPasswordHash, passwordService.hash(request.getNewPassword()))
                .set(User::getUpdatedAt, now));
        // 撤销该用户全部 Refresh Token（所有设备）
        refreshTokenMapper.revokeAllByUserId(user.getId(), now);
        // 递增 token_version：所有已签发 Access 立即 40102（M-02），与改密/撤销在同一事务内
        userMapper.incrementTokenVersion(user.getId());
        log.info("用户修改密码成功，已撤销全部 Refresh Token 并递增 token_version userId={}", user.getId());
    }

    // ------------------------------------------------------------------ 重置密码

    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        String requestedEmail = normalizeEmail(request.getEmail());
        // H-01：先按规范化邮箱在 binary 列上精确查找 USER；验证码只认数据库中的 user.getEmail()
        User user = userMapper.selectByEmailAndRole(requestedEmail, Role.USER);
        boolean found = user != null && user.getEmail() != null && !user.getEmail().isBlank();
        String boundEmail = found ? user.getEmail() : requestedEmail;
        emailCodeService.verifyAndConsume(boundEmail, EmailPurpose.RESET_PASSWORD, request.getEmailCode());

        if (!found) {
            // 管理员邮箱 / 未注册邮箱 / 等价变体：即使影子码被猜中也保持统一 40010，
            // 不暴露账号存在性，也不会命中任何用户
            throw new BusinessException(ErrorCode.EMAIL_CODE_INVALID);
        }

        LocalDateTime now = TimeUtils.now();
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, user.getId())
                .eq(User::getRole, Role.USER)
                .set(User::getPasswordHash, passwordService.hash(request.getNewPassword()))
                .set(User::getUpdatedAt, now));
        refreshTokenMapper.revokeAllByUserId(user.getId(), now);
        // 递增 token_version：所有已签发 Access 立即 40102（M-02），与改密/撤销在同一事务内
        userMapper.incrementTokenVersion(user.getId());
        log.info("用户重置密码成功，已撤销全部 Refresh Token 并递增 token_version userId={}", user.getId());
    }

    // ------------------------------------------------------------------ internals

    /**
     * 欢迎邮件调度（best-effort）：
     * - 在 @Transactional 的 afterCommit 中发送：注册事务未提交/回滚时不会发信；
     * - afterCommit 回调内与 MailSenderService 内双重 try/catch：SMTP 失败、超时、未配置都不影响注册成功；
     * - 非事务上下文（如单元测试直接调用）则同步发送（同样 catch）。
     */
    private void scheduleWelcomeEmail(User user) {
        Runnable send = () -> {
            try {
                mailSenderService.sendWelcomeEmail(user.getEmail(), user.getUsername(), user.getNickname());
            } catch (Exception ex) {
                log.warn("注册欢迎邮件发送异常（不影响注册成功） userId={} username={}: {}",
                        user.getId(), user.getUsername(), ex.toString());
            }
        };
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()
                    && TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        send.run();
                    }
                });
            } else {
                send.run();
            }
        } catch (Exception ex) {
            log.warn("注册欢迎邮件调度失败（不影响注册成功） userId={}: {}", user.getId(), ex.toString());
        }
    }

    private AuthSession issueSession(User user) {
        int tokenVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        GeneratedTokens tokens = jwtService.generate(user.getId(), user.getUsername(), user.getRole(), tokenVersion);
        UserRefreshToken refreshRow = new UserRefreshToken();
        refreshRow.setUserId(user.getId());
        refreshRow.setTokenHash(TokenHasher.sha256Hex(tokens.refreshToken()));
        refreshRow.setExpiresAt(tokens.refreshExpiresAt());
        refreshRow.setRevokedAt(null);
        refreshRow.setCreatedAt(tokens.issuedAt());
        refreshTokenMapper.insert(refreshRow);
        return new AuthSession(tokens.accessToken(), tokens.refreshToken(), tokens.accessExpiresInSeconds(),
                userAssembler.toPrivateVO(user));
    }

    private boolean isReservedUsername(String username) {
        String lowerUsername = username.toLowerCase(Locale.ROOT);
        if (RESERVED_USERNAMES.contains(lowerUsername)) {
            return true;
        }
        String adminUsername = appProperties.admin().username();
        return adminUsername != null && !adminUsername.isBlank()
                && adminUsername.trim().toLowerCase(Locale.ROOT).equals(lowerUsername);
    }

    /**
     * 统一邮箱规范化：NFKC → strip → lowercase；规范化后仍必须非空且 ≤254 字符。
     * 所有邮箱路径（REGISTER 查重/验码、RESET 精确查用户/发码/冷却/验码、管理员初始化）共用同一语义。
     */
    private String normalizeEmail(String rawEmail) {
        String email = EmailNormalizer.normalize(rawEmail);
        if (email == null || email.isEmpty() || TextUtils.length(email) > 254) {
            throw BusinessException.validation("email", "邮箱格式不正确");
        }
        return email;
    }

    private BusinessException refreshInvalid() {
        return new BusinessException(ErrorCode.REFRESH_TOKEN_INVALID, ErrorCode.REFRESH_TOKEN_INVALID.getDefaultMessage());
    }

    private String maskEmail(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
