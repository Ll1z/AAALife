package com.aaalife.config;

import com.aaalife.common.TextUtils;
import com.aaalife.common.TimeUtils;
import com.aaalife.common.EmailNormalizer;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.mapper.UserMapper;
import com.aaalife.security.PasswordService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

/**
 * 启动时根据 ADMIN_USERNAME / ADMIN_PASSWORD / ADMIN_NICKNAME / ADMIN_EMAIL 初始化唯一超级管理员。
 *
 * <p>安全约束：
 * - 仅在数据库尚无 ADMIN 时创建；已存在 ADMIN 则跳过，绝不覆盖密码或修改现有管理员；
 * - 若 ADMIN_USERNAME 已被普通用户占用，仅记录错误并跳过，绝不把普通用户升级为 ADMIN；
 * - 未配置 ADMIN_USERNAME/ADMIN_PASSWORD 时正常启动，仅打印警告；
 * - 管理员密码同样 BCrypt 入库；role 不由任何用户接口写入。</p>
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class AdminInitializer implements ApplicationRunner {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,20}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final String DEFAULT_NICKNAME = "超级管理员";

    private final AppProperties appProperties;
    private final UserMapper userMapper;
    private final PasswordService passwordService;

    @Override
    public void run(ApplicationArguments args) {
        AppProperties.Admin admin = appProperties.admin();
        String rawUsername = TextUtils.trimToNull(admin.username());
        String rawPassword = admin.password();

        if (rawUsername == null || rawPassword == null || rawPassword.isEmpty()) {
            log.warn("AdminInitializer: 未配置 ADMIN_USERNAME / ADMIN_PASSWORD，跳过超级管理员初始化（应用正常启动）");
            return;
        }

        // 与普通用户名一致：保留 ADMIN_USERNAME 的字母大小写；登录/查重按列排序规则大小写不敏感。
        String username = rawUsername;
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            log.error("AdminInitializer: ADMIN_USERNAME 不合法（需 3-20 位字母/数字/下划线），跳过管理员初始化");
            return;
        }
        int passwordLength = TextUtils.length(rawPassword);
        if (passwordLength < 8 || passwordLength > 32) {
            log.error("AdminInitializer: ADMIN_PASSWORD 长度需为 8-32 位，跳过管理员初始化");
            return;
        }

        String nickname = TextUtils.trimToNull(admin.nickname());
        if (nickname == null) {
            nickname = DEFAULT_NICKNAME;
        }
        if (TextUtils.length(nickname) > 30) {
            log.error("AdminInitializer: ADMIN_NICKNAME 超过 30 个字符，跳过管理员初始化");
            return;
        }

        String email = TextUtils.trimToNull(admin.email());
        if (email != null) {
            // 与注册/发码/重置一致的邮箱规范化：NFKC + strip + lowercase（H-01）
            email = EmailNormalizer.normalize(email);
            if (email == null || email.isEmpty() || TextUtils.length(email) > 254
                    || !EMAIL_PATTERN.matcher(email).matches()) {
                log.error("AdminInitializer: ADMIN_EMAIL 格式不合法，跳过管理员初始化");
                return;
            }
        }

        try {
            long adminCount = userMapper.countAdmins();
            if (adminCount > 0) {
                log.info("AdminInitializer: 数据库已存在管理员（{} 个），跳过初始化；不覆盖现有管理员", adminCount);
                return;
            }

            User existing = userMapper.selectByUsername(username);
            if (existing != null) {
                log.error("AdminInitializer: ADMIN_USERNAME '{}' 已被现有用户占用（role={}），"
                        + "不会把普通用户升级为管理员，跳过初始化", username, existing.getRole());
                return;
            }
            if (email != null) {
                User emailOwner = userMapper.selectByEmail(email);
                if (emailOwner != null) {
                    log.error("AdminInitializer: ADMIN_EMAIL 已被现有用户占用（userId={}），跳过初始化",
                            emailOwner.getId());
                    return;
                }
            }

            LocalDateTime now = TimeUtils.now();
            User adminUser = new User();
            adminUser.setUsername(username);
            adminUser.setPasswordHash(passwordService.hash(rawPassword));
            adminUser.setNickname(nickname);
            adminUser.setEmail(email);
            adminUser.setEmailVerifiedAt(null);
            adminUser.setAvatarPath(null);
            adminUser.setBio("");
            adminUser.setRole(Role.ADMIN);
            adminUser.setTokenVersion(0);
            adminUser.setCreatedAt(now);
            adminUser.setUpdatedAt(now);
            userMapper.insert(adminUser);
            log.info("AdminInitializer: 超级管理员初始化完成 username={} id={}", username, adminUser.getId());
        } catch (DuplicateKeyException ex) {
            // 唯一约束（用户名/邮箱/admin_slot）冲突：仅记录并跳过，绝不修改现有用户
            log.error("AdminInitializer: 初始化因唯一约束冲突而跳过（用户名/邮箱/管理员占位已被占用），不修改任何现有用户");
        }
    }
}
