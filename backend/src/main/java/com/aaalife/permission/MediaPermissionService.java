package com.aaalife.permission;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.domain.Media;
import com.aaalife.domain.User;
import com.aaalife.domain.Visibility;
import com.aaalife.mapper.FriendRelationMapper;
import com.aaalife.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 统一权限判定工具类（docs/02 §1.3）：所有列表、详情、stream、download、PATCH、DELETE
 * 都必须经过这里，Controller 与其它 Service 不允许零散写可见性 if。
 *
 * <ul>
 *   <li>{@link #resolveListVisibilities}：列表可见集合；</li>
 *   <li>{@link #assertCanView}：单条查看（详情/预览流/下载）；</li>
 *   <li>{@link #assertCanManage}：单条管理（PATCH/DELETE，仅上传者本人）；</li>
 *   <li>{@link #isFriend}：好友判断，只读 friend_relation(user_id=viewer, friend_id=owner)。</li>
 * </ul>
 *
 * <p>管理员旁路分支仅预留给第 3 期后台审计路径（直接以 admin 身份调用本服务）；
 * 第 1 期普通用户路由在 JwtAuthenticationFilter 已对 ADMIN Token 返回 40300。</p>
 */
@Service
@RequiredArgsConstructor
public class MediaPermissionService {

    private static final EnumSet<Visibility> ALL_VISIBILITIES = EnumSet.allOf(Visibility.class);
    private static final Set<Visibility> PUBLIC_ONLY = EnumSet.of(Visibility.PUBLIC);
    private static final Set<Visibility> PUBLIC_AND_FRIENDS = EnumSet.of(Visibility.PUBLIC, Visibility.FRIENDS);

    private final FriendRelationMapper friendRelationMapper;

    /**
     * 列表可见范围：
     * 管理员（仅后台审计）→ 全部；本人 → 全部；游客 → PUBLIC；
     * 好友 → PUBLIC+FRIENDS；非好友 → PUBLIC。
     */
    public Set<Visibility> resolveListVisibilities(LoginUser viewer, User owner) {
        if (viewer != null && viewer.isAdmin()) {
            return ALL_VISIBILITIES;
        }
        if (owner == null) {
            return PUBLIC_ONLY;
        }
        if (viewer != null && Objects.equals(viewer.id(), owner.getId())) {
            return ALL_VISIBILITIES;
        }
        if (viewer == null) {
            return PUBLIC_ONLY;
        }
        return isFriend(viewer.id(), owner.getId()) ? PUBLIC_AND_FRIENDS : PUBLIC_ONLY;
    }

    /**
     * 单条查看权限（详情 / stream / download 共用）：
     * 管理员旁路 → 允许；本人 → 允许；PUBLIC → 允许；
     * 游客 → 40100；FRIENDS 且好友 → 允许；其余 → 40301；资源不存在 → 40402。
     */
    public void assertCanView(LoginUser viewer, Media media) {
        assertMediaExists(media);
        if (viewer != null && viewer.isAdmin()) {
            // 管理员 bypass：第 3 期后台审计路径直接调用；第 1 期普通路由不可达（过滤器 40300）
            return;
        }
        if (viewer != null && Objects.equals(viewer.id(), media.getUserId())) {
            return;
        }
        if (media.getVisibility() == Visibility.PUBLIC) {
            return;
        }
        if (viewer == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "请先登录后查看该资源");
        }
        if (media.getVisibility() == Visibility.FRIENDS && isFriend(viewer.id(), media.getUserId())) {
            return;
        }
        throw new BusinessException(ErrorCode.MEDIA_FORBIDDEN, ErrorCode.MEDIA_FORBIDDEN.getDefaultMessage());
    }

    /**
     * 单条管理权限（PATCH / DELETE）：仅上传者本人；管理员只读、不可改删；
     * 其他登录用户（含好友）→ 40302；资源不存在 → 40402；未登录 → 40100。
     */
    public void assertCanManage(LoginUser viewer, Media media) {
        assertMediaExists(media);
        if (viewer == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        if (viewer.isAdmin() || !Objects.equals(viewer.id(), media.getUserId())) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_OWNED, ErrorCode.MEDIA_NOT_OWNED.getDefaultMessage());
        }
    }

    /** 好友判断唯一依据：friend_relation 存在 (user_id=viewerId, friend_id=ownerId) 一行。 */
    public boolean isFriend(Long viewerId, Long ownerId) {
        if (viewerId == null || ownerId == null || viewerId.equals(ownerId)) {
            return false;
        }
        return friendRelationMapper.countRelation(viewerId, ownerId) > 0;
    }

    /** 管理权身份判断（供后续后台接口与业务层复用）。 */
    public boolean isAdmin(LoginUser viewer) {
        return viewer != null && viewer.isAdmin();
    }

    /** 单条判定布尔版（便于后续接口/单元测试使用；内部仍复用 assertCanView）。 */
    public boolean canView(LoginUser viewer, Media media) {
        try {
            assertCanView(viewer, media);
            return true;
        } catch (BusinessException ex) {
            return false;
        }
    }

    private void assertMediaExists(Media media) {
        if (media == null) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND, ErrorCode.MEDIA_NOT_FOUND.getDefaultMessage());
        }
    }
}
