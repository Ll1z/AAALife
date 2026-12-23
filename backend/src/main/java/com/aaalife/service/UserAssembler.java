package com.aaalife.service;

import com.aaalife.domain.Media;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.domain.FriendApply;
import com.aaalife.domain.FriendRelation;
import com.aaalife.domain.User;
import com.aaalife.dto.admin.AdminProfileVO;
import com.aaalife.dto.friend.FriendApplyVO;
import com.aaalife.dto.friend.FriendUserBriefVO;
import com.aaalife.dto.friend.FriendVO;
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
        if (user == null) {
            return null;
        }
        return avatarUrl(user.getUsername(), user.getAvatarPath());
    }

    /** 头像 URL（从聚合查询行里的 username + avatar_path 计算，供管理员只读列表复用同一版本摘要规则）。 */
    public String avatarUrl(String username, String avatarPath) {
        if (username == null || avatarPath == null || avatarPath.isBlank()) {
            return null;
        }
        String version = TokenHasher.sha256Hex(avatarPath).substring(0, 8);
        return "/api/users/" + username + "/avatar?v=" + version;
    }

    /** 管理员当前资料（AdminProfileVO 与登录响应 admin 字段一致；不含密码等敏感字段）。 */
    public AdminProfileVO toAdminProfileVO(User user) {
        if (user == null) {
            return null;
        }
        return new AdminProfileVO(user.getId(), user.getUsername(), user.getNickname(), user.getEmail(),
                avatarUrl(user), user.getRole());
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

    /** 好友申请 / 好友列表中的用户摘要（不含 email / role / 存储路径）。 */
    public FriendUserBriefVO toFriendBriefVO(User user) {
        if (user == null) {
            return null;
        }
        return new FriendUserBriefVO(user.getId(), user.getUsername(), user.getNickname(), avatarUrl(user));
    }

    public FriendApplyVO toFriendApplyVO(FriendApply apply, User fromUser, User toUser) {
        return new FriendApplyVO(
                apply.getId(),
                apply.getStatus(),
                toFriendBriefVO(fromUser),
                toFriendBriefVO(toUser),
                apply.getCreatedAt(),
                apply.getUpdatedAt()
        );
    }

    /** FriendVO：id/username/nickname/avatarUrl 取好友用户，bio 空值归一为 ""，becameFriendsAt 取关系行 created_at。 */
    public FriendVO toFriendVO(FriendRelation relation, User friend) {
        return new FriendVO(
                friend.getId(),
                friend.getUsername(),
                friend.getNickname(),
                avatarUrl(friend),
                friend.getBio() == null ? "" : friend.getBio(),
                relation.getCreatedAt()
        );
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
                "/api/media/" + media.getId() + "/download",
                media.getProcessStatus() == null ? ProcessStatus.READY : media.getProcessStatus(),
                media.getOriginalSize(),
                media.getWidth(),
                media.getHeight(),
                media.getDurationMs(),
                media.getProcessedAt(),
                playbackSize(media),
                coverUrl(media, "/api/media/" + media.getId() + "/cover")
        );
    }

    /** 第 4b 期：默认播放流字节数；无播放版（旧视频/图片）为 null；复用 main 时 = fileSize。 */
    private Long playbackSize(Media media) {
        if (media.getPlaybackKey() == null || media.getPlaybackKey().isBlank()) {
            return null;
        }
        if (media.getPlaybackSize() != null) {
            return media.getPlaybackSize();
        }
        return media.getFileSize() == null ? 0L : media.getFileSize();
    }

    /** 第 4b 期：READY 且有封面才返回 URL（普通端 /api/media/{id}/cover）；旧行/非 READY → null。 */
    static String coverUrl(Media media, String urlWhenPresent) {
        ProcessStatus status = media.getProcessStatus() == null ? ProcessStatus.READY : media.getProcessStatus();
        boolean hasCover = media.getCoverKey() != null && !media.getCoverKey().isBlank();
        return status == ProcessStatus.READY && hasCover ? urlWhenPresent : null;
    }

    public String homepagePath(String username) {
        return "/u/" + username;
    }
}
