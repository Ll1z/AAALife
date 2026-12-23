package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.PageResult;
import com.aaalife.common.TextUtils;
import com.aaalife.common.TimeUtils;
import com.aaalife.dto.admin.AdminFriendApplyQuery;
import com.aaalife.dto.admin.AdminFriendApplyVO;
import com.aaalife.dto.admin.AdminFriendVO;
import com.aaalife.dto.admin.AdminMediaQuery;
import com.aaalife.dto.admin.AdminMediaVO;
import com.aaalife.dto.admin.AdminOverviewVO;
import com.aaalife.dto.admin.AdminPageQuery;
import com.aaalife.dto.admin.AdminUserBriefVO;
import com.aaalife.dto.admin.AdminUserVO;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.mapper.AdminQueryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 第 3 期管理员只读数据服务（docs/13 §3）：总览、用户总览、全部素材（含 PRIVATE）、好友关系、好友申请记录。
 * 所有方法只读；不提供任何管理员写操作（除 AdminAuthService 的登录/刷新/退出）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminService {

    private static final int KEYWORD_MAX_LENGTH = 100;

    private final AdminQueryMapper adminQueryMapper;
    private final UserAssembler userAssembler;

    // ------------------------------------------------------------------ 总览

    public AdminOverviewVO getOverview() {
        LocalDateTime now = TimeUtils.now();
        LocalDateTime since = now.minusDays(7);
        return new AdminOverviewVO(
                adminQueryMapper.countUsers(),
                adminQueryMapper.countRegularUsers(),
                adminQueryMapper.countAdminUsers(),
                adminQueryMapper.countUsersCreatedSince(since),
                adminQueryMapper.countMedia(),
                adminQueryMapper.countImageMedia(),
                adminQueryMapper.countVideoMedia(),
                adminQueryMapper.sumMediaBytes(),
                adminQueryMapper.countPublicMedia(),
                adminQueryMapper.countFriendsMedia(),
                adminQueryMapper.countPrivateMedia(),
                adminQueryMapper.countFriendPairs(),
                adminQueryMapper.countFriendApplies(),
                adminQueryMapper.countPendingFriendApplies(),
                now
        );
    }

    // ------------------------------------------------------------------ 用户总览

    public PageResult<AdminUserVO> listUsers(AdminPageQuery query) {
        String kw = escapedKeyword(query.getKeyword());
        int page = query.getPage();
        int size = query.getSize();
        long total = adminQueryMapper.countAdminUsersFiltered(kw);
        long offset = offset(page, size);
        List<AdminUserVO> items = (total == 0 || offset >= total)
                ? List.of()
                : adminQueryMapper.selectAdminUsers(kw, offset, size).stream().map(this::toAdminUserVO).toList();
        return new PageResult<>(items, page, size, total, totalPages(total, size));
    }

    private AdminUserVO toAdminUserVO(AdminQueryMapper.UserRow row) {
        return new AdminUserVO(
                row.getId(),
                row.getUsername(),
                row.getNickname(),
                row.getEmail(),
                row.getRole(),
                row.getBio() == null ? "" : row.getBio(),
                userAssembler.avatarUrl(row.getUsername(), row.getAvatarPath()),
                row.getCreatedAt(),
                row.getMediaCount() == null ? 0L : row.getMediaCount(),
                row.getFriendCount() == null ? 0L : row.getFriendCount()
        );
    }

    // ------------------------------------------------------------------ 全部素材（含 PRIVATE）

    public PageResult<AdminMediaVO> listMedia(AdminMediaQuery query) {
        String kw = escapedKeyword(query.getKeyword());
        Long userId = query.getUserId();
        String visibility = query.getVisibility();
        String mediaType = query.getType();
        boolean oldest = "OLDEST".equals(query.getSort());
        int page = query.getPage();
        int size = query.getSize();
        long total = adminQueryMapper.countAdminMedia(kw, userId, visibility, mediaType);
        long offset = offset(page, size);
        List<AdminMediaVO> items = (total == 0 || offset >= total)
                ? List.of()
                : adminQueryMapper.selectAdminMedia(kw, userId, visibility, mediaType, oldest, offset, size)
                .stream().map(this::toAdminMediaVO).toList();
        return new PageResult<>(items, page, size, total, totalPages(total, size));
    }

    public AdminMediaVO getMedia(Long id) {
        AdminQueryMapper.MediaRow row = adminQueryMapper.selectAdminMediaById(id);
        if (row == null) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND);
        }
        return toAdminMediaVO(row);
    }

    AdminMediaVO toAdminMediaVO(AdminQueryMapper.MediaRow row) {
        AdminUserBriefVO owner = brief(row.getOwnerId(), row.getOwnerUsername(), row.getOwnerNickname(),
                row.getOwnerEmail(), row.getOwnerAvatarPath());
        ProcessStatus status = row.getProcessStatus() == null ? ProcessStatus.READY : row.getProcessStatus();
        Long playbackSize = row.getPlaybackKey() == null || row.getPlaybackKey().isBlank() ? null
                : (row.getPlaybackSize() != null ? row.getPlaybackSize()
                : (row.getFileSize() == null ? 0L : row.getFileSize()));
        String coverUrl = status == ProcessStatus.READY && row.getCoverKey() != null
                && !row.getCoverKey().isBlank() ? "/api/admin/media/" + row.getId() + "/cover" : null;
        return new AdminMediaVO(
                row.getId(),
                owner,
                row.getTitle() == null ? "" : row.getTitle(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.getMediaType(),
                row.getOriginalName(),
                row.getMimeType(),
                row.getFileSize() == null ? 0L : row.getFileSize(),
                row.getVisibility(),
                row.getCreatedAt(),
                row.getUpdatedAt(),
                "/api/admin/media/" + row.getId() + "/stream",
                "/api/admin/media/" + row.getId() + "/download",
                row.getProcessStatus() == null ? ProcessStatus.READY : row.getProcessStatus(),
                row.getOriginalSize(),
                row.getWidth(),
                row.getHeight(),
                row.getDurationMs(),
                row.getProcessedAt(),
                row.getProcessError(),
                playbackSize,
                coverUrl
        );
    }

    // ------------------------------------------------------------------ 好友关系（每对唯一）

    public PageResult<AdminFriendVO> listFriends(AdminPageQuery query) {
        String kw = escapedKeyword(query.getKeyword());
        int page = query.getPage();
        int size = query.getSize();
        long total = adminQueryMapper.countAdminFriends(kw);
        long offset = offset(page, size);
        List<AdminFriendVO> items = (total == 0 || offset >= total)
                ? List.of()
                : adminQueryMapper.selectAdminFriends(kw, offset, size).stream().map(this::toAdminFriendVO).toList();
        return new PageResult<>(items, page, size, total, totalPages(total, size));
    }

    private AdminFriendVO toAdminFriendVO(AdminQueryMapper.FriendRow row) {
        return new AdminFriendVO(
                row.getId(),
                brief(row.getUserAId(), row.getUserAUsername(), row.getUserANickname(),
                        row.getUserAEmail(), row.getUserAAvatarPath()),
                brief(row.getUserBId(), row.getUserBUsername(), row.getUserBNickname(),
                        row.getUserBEmail(), row.getUserBAvatarPath()),
                row.getCreatedAt()
        );
    }

    // ------------------------------------------------------------------ 好友申请记录（全部历史状态）

    public PageResult<AdminFriendApplyVO> listFriendApplies(AdminFriendApplyQuery query) {
        String kw = escapedKeyword(query.getKeyword());
        String status = query.getStatus();
        int page = query.getPage();
        int size = query.getSize();
        long total = adminQueryMapper.countAdminFriendApplies(kw, status);
        long offset = offset(page, size);
        List<AdminFriendApplyVO> items = (total == 0 || offset >= total)
                ? List.of()
                : adminQueryMapper.selectAdminFriendApplies(kw, status, offset, size)
                .stream().map(this::toAdminFriendApplyVO).toList();
        return new PageResult<>(items, page, size, total, totalPages(total, size));
    }

    private AdminFriendApplyVO toAdminFriendApplyVO(AdminQueryMapper.FriendApplyRow row) {
        return new AdminFriendApplyVO(
                row.getId(),
                row.getStatus(),
                brief(row.getFromId(), row.getFromUsername(), row.getFromNickname(),
                        row.getFromEmail(), row.getFromAvatarPath()),
                brief(row.getToId(), row.getToUsername(), row.getToNickname(),
                        row.getToEmail(), row.getToAvatarPath()),
                row.getCreatedAt(),
                row.getUpdatedAt()
        );
    }

    // ------------------------------------------------------------------ helpers

    private AdminUserBriefVO brief(Long id, String username, String nickname, String email, String avatarPath) {
        return new AdminUserBriefVO(id, username, nickname, email,
                userAssembler.avatarUrl(username, avatarPath));
    }

    /**
     * keyword：原始值 strip；空串视为不筛选；strip 后 Unicode 码点长度 >100 → 40001 fieldErrors.keyword。
     * 然后在进入 LIKE 前转义字面量通配符（先 \，再 % 与 _），MySQL LIKE 默认反斜杠转义。
     */
    private static String escapedKeyword(String rawKeyword) {
        if (rawKeyword == null) {
            return null;
        }
        String trimmed = rawKeyword.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (TextUtils.length(trimmed) > KEYWORD_MAX_LENGTH) {
            throw BusinessException.validation("keyword", "keyword 长度不能超过 100 个字符");
        }
        return trimmed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static long offset(int page, int size) {
        return (long) (page - 1) * size;
    }

    private static long totalPages(long total, int size) {
        return total == 0 ? 0L : (total + size - 1) / size;
    }
}
