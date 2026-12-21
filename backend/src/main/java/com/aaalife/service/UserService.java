package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.FieldErrorCollector;
import com.aaalife.common.FileNameUtils;
import com.aaalife.common.TextUtils;
import com.aaalife.common.TimeUtils;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.dto.user.UpdateProfileRequest;
import com.aaalife.dto.user.UserPrivateVO;
import com.aaalife.dto.user.UserPublicVO;
import com.aaalife.mapper.UserMapper;
import com.aaalife.permission.MediaPermissionService;
import com.aaalife.security.LoginUser;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 用户资料 / 头像 / 公开主页 服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final MediaPermissionService mediaPermissionService;
    private final FileValidator fileValidator;
    private final FileStorageService fileStorageService;
    private final UserAssembler userAssembler;

    /** 头像二进制流描述。 */
    public record AvatarFile(Path path, String mimeType) {
    }

    public UserPrivateVO getPrivate(LoginUser current) {
        return userAssembler.toPrivateVO(requireCurrentUser(current));
    }

    /**
     * 仅允许修改自己的 nickname / bio；username/email/role/password 不在 DTO 中，传入也会被忽略。
     */
    public UserPrivateVO updateProfile(LoginUser current, UpdateProfileRequest request) {
        boolean hasNickname = request.getNickname() != null;
        boolean hasBio = request.getBio() != null;
        if (!hasNickname && !hasBio) {
            throw BusinessException.validation("request", "至少提供 nickname 或 bio 之一");
        }

        String newNickname = null;
        FieldErrorCollector errors = new FieldErrorCollector();
        if (hasNickname) {
            newNickname = request.getNickname().strip();
            int length = TextUtils.length(newNickname);
            if (length < 1 || length > 30) {
                errors.add("nickname", "昵称长度需为 1-30 个字符");
            }
        }
        if (hasBio && TextUtils.length(request.getBio()) > 500) {
            errors.add("bio", "个人简介长度不能超过 500 个字符");
        }
        errors.throwIfAny();

        User user = requireCurrentUser(current);
        LambdaUpdateWrapper<User> update = new LambdaUpdateWrapper<User>().eq(User::getId, user.getId());
        if (hasNickname) {
            update.set(User::getNickname, newNickname);
        }
        if (hasBio) {
            update.set(User::getBio, request.getBio());
        }
        update.set(User::getUpdatedAt, TimeUtils.now());
        userMapper.update(null, update);

        return userAssembler.toPrivateVO(requireCurrentUser(current));
    }

    /**
     * 上传/更换头像：校验规则复用统一图片校验器（jpg/jpeg/png/gif/webp、≤50MiB、MIME/魔数一致）；
     * 存入 {UPLOAD_DIR}/{userId}/avatars/{uuid}.{ext}，更新 avatar_path 后删除旧头像。
     */
    public UserPrivateVO uploadAvatar(LoginUser current, MultipartFile file) {
        FileValidator.ValidatedFile validated = fileValidator.validateImage(file);
        User user = requireCurrentUser(current);

        String relativeKey = fileStorageService.newAvatarKey(user.getId(), validated.extension());
        fileStorageService.store(file, relativeKey);
        try {
            int updated = userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, user.getId())
                    .set(User::getAvatarPath, relativeKey)
                    .set(User::getUpdatedAt, TimeUtils.now()));
            if (updated != 1) {
                throw new BusinessException(ErrorCode.USER_NOT_FOUND);
            }
        } catch (RuntimeException ex) {
            // DB 更新失败：清理刚写入的新头像文件，旧头像保持不变
            fileStorageService.deleteQuietly(relativeKey);
            log.error("头像保存失败，已清理新落盘文件 userId={} key={}", user.getId(), relativeKey, ex);
            if (ex instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "头像保存失败，请稍后重试");
        }

        String oldAvatarPath = user.getAvatarPath();
        if (oldAvatarPath != null && !oldAvatarPath.isBlank() && !oldAvatarPath.equals(relativeKey)) {
            fileStorageService.deleteQuietly(oldAvatarPath);
        }

        return userAssembler.toPrivateVO(requireCurrentUser(current));
    }

    /** 公开主页资料：仅 role=USER；管理员用户名同样 40401；isSelf/isFriend 按当前登录者计算。 */
    public UserPublicVO getPublicProfile(LoginUser viewer, String rawUsername) {
        User target = getPublicUserOrThrow(rawUsername);
        boolean isSelf = viewer != null && Objects.equals(viewer.id(), target.getId());
        boolean isFriend = viewer != null && !isSelf
                && mediaPermissionService.isFriend(viewer.id(), target.getId());
        return userAssembler.toPublicVO(target, isSelf, isFriend);
    }

    /**
     * 公开头像流：用户不存在/管理员/未设置头像 → 404；不暴露真实存储路径。
     */
    public AvatarFile getAvatar(String rawUsername) {
        User target = getPublicUserOrThrow(rawUsername);
        String avatarPath = target.getAvatarPath();
        if (avatarPath == null || avatarPath.isBlank()) {
            throw new BusinessException(ErrorCode.AVATAR_NOT_FOUND, "该用户尚未设置头像");
        }
        Path path = fileStorageService.resolveExisting(avatarPath);
        if (path == null) {
            log.warn("用户头像元数据存在但磁盘文件缺失 userId={} avatarPath={}", target.getId(), avatarPath);
            throw new BusinessException(ErrorCode.AVATAR_NOT_FOUND, "头像文件不存在");
        }
        String mime = mimeFromAvatarPath(avatarPath);
        try {
            if (Files.size(path) < 0) {
                throw new BusinessException(ErrorCode.AVATAR_NOT_FOUND, "头像文件不存在");
            }
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.AVATAR_NOT_FOUND, "头像文件不存在");
        }
        return new AvatarFile(path, mime);
    }

    /** 公开主页/列表/头像共用：按用户名查 role=USER；不存在或为管理员 → 40401。 */
    public User getPublicUserOrThrow(String rawUsername) {
        // username 列为 utf8mb4_0900_ai_ci：公开主页/头像/列表按大小写不敏感查找，
        // 查询结果使用数据库保存的注册时大小写（不改变展示）。
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.isEmpty()) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        User user = userMapper.selectByUsernameAndRole(username, Role.USER);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        return user;
    }

    /** 从数据库加载当前登录用户；Token 有效但用户已不存在/不是 USER 时按凭证无效处理。 */
    public User requireCurrentUser(LoginUser current) {
        if (current == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        User user = userMapper.selectById(current.id());
        if (user == null || user.getRole() != Role.USER) {
            throw new BusinessException(ErrorCode.ACCESS_TOKEN_INVALID, "登录凭证无效");
        }
        return user;
    }

    private String mimeFromAvatarPath(String avatarPath) {
        String extension = FileNameUtils.extensionOf(avatarPath);
        if (extension == null) {
            return "application/octet-stream";
        }
        return switch (extension) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            default -> "application/octet-stream";
        };
    }
}
