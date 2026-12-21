package com.aaalife.service;

import com.aaalife.domain.Media;
import com.aaalife.domain.User;
import com.aaalife.dto.media.MediaOwnerVO;
import com.aaalife.dto.media.MediaVO;
import com.aaalife.dto.user.UserPrivateVO;
import com.aaalife.dto.user.UserPublicVO;
import com.aaalife.security.TokenHasher;
import org.springframework.stereotype.Component;

/**
 * 实体 → VO 统一装配：URL 一律为相对 API 路径，绝不暴露磁盘路径/storage_key。
 */
@Component
public class UserAssembler {

    /** 头像 URL 带版本参数（avatar_path 摘要前 8 位），换头像后自动失效缓存。 */
    public String avatarUrl(User user) {
        if (user == null || user.getAvatarPath() == null || user.getAvatarPath().isBlank()) {
            return null;
        }
        String version = TokenHasher.sha256Hex(user.getAvatarPath()).substring(0, 8);
        return "/api/users/" + user.getUsername() + "/avatar?v=" + version;
    }

    public UserPrivateVO toPrivateVO(User user) {
        return new UserPrivateVO(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getEmail(),
                user.getBio() == null ? "" : user.getBio(),
                avatarUrl(user),
                user.getRole(),
                user.getCreatedAt(),
                homepagePath(user.getUsername())
        );
    }

    public UserPublicVO toPublicVO(User user, boolean isSelf, boolean isFriend) {
        return new UserPublicVO(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getBio() == null ? "" : user.getBio(),
                avatarUrl(user),
                user.getCreatedAt(),
                homepagePath(user.getUsername()),
                isSelf,
                isFriend
        );
    }

    public MediaOwnerVO toOwnerVO(User user) {
        if (user == null) {
            return null;
        }
        return new MediaOwnerVO(user.getId(), user.getUsername(), user.getNickname(), avatarUrl(user));
    }

    public MediaVO toMediaVO(Media media, User owner) {
        return toMediaVO(media, toOwnerVO(owner));
    }

    public MediaVO toMediaVO(Media media, MediaOwnerVO owner) {
        return new MediaVO(
                media.getId(),
                owner,
                media.getTitle(),
                media.getDescription() == null ? "" : media.getDescription(),
                media.getMediaType(),
                media.getOriginalName(),
                media.getMimeType(),
                media.getFileSize() == null ? 0L : media.getFileSize(),
                media.getVisibility(),
                media.getCreatedAt(),
                media.getUpdatedAt(),
                "/api/media/" + media.getId() + "/stream",
                "/api/media/" + media.getId() + "/download"
        );
    }

    public String homepagePath(String username) {
        return "/u/" + username;
    }
}
