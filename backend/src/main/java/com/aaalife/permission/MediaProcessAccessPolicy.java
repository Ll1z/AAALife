package com.aaalife.permission;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.domain.Media;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.security.LoginUser;

import java.util.Objects;

/**
 * 第 4 期：媒体处理状态（process_status）对列表/详情/stream/download 的访问规则（纯函数，便于单测）。
 *
 * <p>前提：可见性鉴权（{@link MediaPermissionService#assertCanView}）已通过。规则：</p>
 * <ul>
 *   <li>README：所有人可见（照旧）；</li>
 *   <li>非 READY：非 owner/admin（游客/好友/其他登录用户）→ 40402（不暴露“正在处理/失败”的存在性）；</li>
 *   <li>非 READY：owner/admin → PENDING/PROCESSING → 40930；FAILED → 40931。</li>
 * </ul>
 *
 * <p>列表：owner（本人）可见全部状态；非 owner 只返回 READY（管理员素材 API 另走管理员查询、不过滤）。</p>
 */
public final class MediaProcessAccessPolicy {

    private MediaProcessAccessPolicy() {
    }

    /** 非 owner 的素材列表只返回 READY；owner（按 viewer.id == ownerId）返回全部状态。 */
    public static boolean shouldRestrictListToReady(LoginUser viewer, Long ownerId) {
        return viewer == null || viewer.id() == null || !Objects.equals(viewer.id(), ownerId);
    }

    public static boolean isOwnerOrAdmin(LoginUser viewer, Media media) {
        return viewer != null
                && (viewer.isAdmin() || (viewer.id() != null && Objects.equals(viewer.id(), media.getUserId())));
    }

    /**
     * 在可见性鉴权通过后，按处理状态决定是否可读；不可读时抛出 40402 / 40930 / 40931。
     */
    public static void assertReadable(LoginUser viewer, Media media) {
        ProcessStatus status = media.getProcessStatus() == null ? ProcessStatus.READY : media.getProcessStatus();
        if (status == ProcessStatus.READY) {
            return;
        }
        if (!isOwnerOrAdmin(viewer, media)) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND, ErrorCode.MEDIA_NOT_FOUND.getDefaultMessage());
        }
        if (status == ProcessStatus.FAILED) {
            throw new BusinessException(ErrorCode.MEDIA_PROCESS_FAILED, ErrorCode.MEDIA_PROCESS_FAILED.getDefaultMessage());
        }
        // PENDING / PROCESSING
        throw new BusinessException(ErrorCode.MEDIA_PROCESSING, ErrorCode.MEDIA_PROCESSING.getDefaultMessage());
    }
}
