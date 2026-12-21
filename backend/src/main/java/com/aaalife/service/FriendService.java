package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.TimeUtils;
import com.aaalife.domain.FriendApply;
import com.aaalife.domain.FriendApplyStatus;
import com.aaalife.domain.FriendRelation;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.dto.friend.FriendApplyVO;
import com.aaalife.dto.friend.FriendDeleteResponse;
import com.aaalife.dto.friend.FriendListVO;
import com.aaalife.dto.friend.FriendRequestsVO;
import com.aaalife.dto.friend.FriendStatus;
import com.aaalife.dto.friend.FriendStatusVO;
import com.aaalife.dto.friend.FriendVO;
import com.aaalife.dto.friend.SendFriendRequest;
import com.aaalife.mapper.FriendApplyMapper;
import com.aaalife.mapper.FriendRelationMapper;
import com.aaalife.mapper.UserMapper;
import com.aaalife.security.LoginUser;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 第 2 期好友体系服务（docs/10）：好友列表、待处理申请列表、关系状态、发送/同意/拒绝/撤销、删除好友。
 *
 * <p>状态机与并发约定：
 * <ul>
 *   <li>发送申请：事务内按 id 升序对双方 {@code user} 行 {@code FOR UPDATE}（串行化 A→B 与 B→A，
 *       避免两个方向同时 PENDING）；按 已是好友→我方 outgoing→对方 incoming 的顺序判定 40911/40910/40912；
 *       仍由 friend_apply 唯一待处理索引兜底（DuplicateKeyException → 40910）。</li>
 *   <li>同意/拒绝/撤销：先 {@code SELECT ... FOR UPDATE} 锁申请行，按契约顺序校验（40410 → 40321/40322 → 40913），
 *       再做 {@code UPDATE ... WHERE id=? AND status='PENDING'} 条件更新（0 行 → 40913）。</li>
 *   <li>同意：条件更新 ACCEPTED 后，同一事务 {@code INSERT IGNORE} 双向两行 friend_relation（created_at 相同、幂等）。</li>
 *   <li>删除好友：单条 SQL 原子删除双向两行；0 行 → 40411；不删 friend_apply 历史、不删素材。</li>
 * </ul>
 * 好友权限本身不由本服务计算：FRIENDS 可见性始终由 {@code MediaPermissionService} 实时读取 friend_relation。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FriendService {

    private final FriendApplyMapper friendApplyMapper;
    private final FriendRelationMapper friendRelationMapper;
    private final UserMapper userMapper;
    private final UserAssembler userAssembler;

    // ------------------------------------------------------------------ 查询

    /** 好友列表（仅当前用户）：按 friend_relation.created_at DESC, id DESC；不含 email。 */
    public FriendListVO listFriends(LoginUser current) {
        List<FriendRelation> relations = friendRelationMapper.selectByUserIdOrdered(current.id());
        if (relations.isEmpty()) {
            return new FriendListVO(List.of(), 0L);
        }
        List<Long> friendIds = relations.stream().map(FriendRelation::getFriendId).distinct().toList();
        Map<Long, User> users = loadUsers(friendIds);
        List<FriendVO> items = new ArrayList<>(relations.size());
        for (FriendRelation relation : relations) {
            User friend = users.get(relation.getFriendId());
            // 仅返回仍存在且 role=USER 的用户（管理员不进入好友体系；正常 API 不可能建立管理员关系）
            if (friend != null && friend.getRole() == Role.USER) {
                items.add(userAssembler.toFriendVO(relation, friend));
            }
        }
        return new FriendListVO(items, items.size());
    }

    /** 待处理好友申请（仅 PENDING）：incoming=发给我的，outgoing=我发出的；均按 created_at DESC, id DESC。 */
    public FriendRequestsVO listPendingRequests(LoginUser current) {
        List<FriendApply> incoming = friendApplyMapper.selectPendingIncoming(current.id());
        List<FriendApply> outgoing = friendApplyMapper.selectPendingOutgoing(current.id());
        Set<Long> userIds = new LinkedHashSet<>();
        for (FriendApply apply : incoming) {
            userIds.add(apply.getFromUserId());
            userIds.add(apply.getToUserId());
        }
        for (FriendApply apply : outgoing) {
            userIds.add(apply.getFromUserId());
            userIds.add(apply.getToUserId());
        }
        Map<Long, User> users = loadUsers(userIds);
        List<FriendApplyVO> incomingVOs = incoming.stream()
                .map(apply -> userAssembler.toFriendApplyVO(apply,
                        users.get(apply.getFromUserId()), users.get(apply.getToUserId())))
                .toList();
        List<FriendApplyVO> outgoingVOs = outgoing.stream()
                .map(apply -> userAssembler.toFriendApplyVO(apply,
                        users.get(apply.getFromUserId()), users.get(apply.getToUserId())))
                .toList();
        return new FriendRequestsVO(incomingVOs, outgoingVOs);
    }

    /**
     * 当前登录用户与目标用户的关系状态。
     * 优先级（docs/10 §3.3）：FRIEND → PENDING_OUTGOING → PENDING_INCOMING → NONE。
     * 目标不存在/ADMIN → 40401；userId 非正 → 40001；目标是自己 → NONE。
     */
    public FriendStatusVO getStatus(LoginUser current, Long userId) {
        if (userId == null || userId <= 0) {
            throw BusinessException.validation("userId", "userId 必须为正整数");
        }
        if (Objects.equals(current.id(), userId)) {
            // 自己：不存在“与自己的好友关系”，固定 NONE（正常前端不会调用）
            return new FriendStatusVO(FriendStatus.NONE, null, null);
        }
        User target = userMapper.selectById(userId);
        if (target == null || target.getRole() != Role.USER) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        FriendRelation relation = friendRelationMapper.selectRelation(current.id(), userId);
        if (relation != null) {
            return new FriendStatusVO(FriendStatus.FRIEND, null, relation.getCreatedAt());
        }
        FriendApply outgoing = friendApplyMapper.selectPending(current.id(), userId);
        if (outgoing != null) {
            return new FriendStatusVO(FriendStatus.PENDING_OUTGOING, outgoing.getId(), null);
        }
        FriendApply incoming = friendApplyMapper.selectPending(userId, current.id());
        if (incoming != null) {
            return new FriendStatusVO(FriendStatus.PENDING_INCOMING, incoming.getId(), null);
        }
        return new FriendStatusVO(FriendStatus.NONE, null, null);
    }

    // ------------------------------------------------------------------ 发送申请

    /**
     * 发送好友申请。校验顺序（docs/10 §3.4）：
     * toUserId 非空正整数（40001）→ 自己（40020）→ 目标不存在/ADMIN（40401）→
     * 已是好友（40911）→ 我方已有 outgoing PENDING（40910）→ 对方已有 incoming PENDING（40912）→ 插入。
     */
    @Transactional
    public FriendApplyVO sendRequest(LoginUser current, SendFriendRequest request) {
        long toUserId = parseToUserId(request);
        long currentId = current.id();
        if (toUserId == currentId) {
            throw new BusinessException(ErrorCode.FRIEND_SELF);
        }

        // 按主键升序锁双方用户行（固定顺序避免死锁）：串行化 A→B 与 B→A 的并发申请，
        // 保证在锁释放后的检查中能看到对方刚提交的 PENDING/关系，不会出现双向同时 PENDING。
        long firstId = Math.min(currentId, toUserId);
        long secondId = Math.max(currentId, toUserId);
        User firstUser = userMapper.selectByIdForUpdate(firstId);
        User secondUser = userMapper.selectByIdForUpdate(secondId);
        User currentUser = currentId == firstId ? firstUser : secondUser;
        User target = toUserId == firstId ? firstUser : secondUser;

        if (currentUser == null || currentUser.getRole() != Role.USER) {
            throw new BusinessException(ErrorCode.ACCESS_TOKEN_INVALID, "登录凭证无效");
        }
        if (target == null || target.getRole() != Role.USER) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        if (friendRelationMapper.countRelation(currentId, toUserId) > 0) {
            throw new BusinessException(ErrorCode.ALREADY_FRIENDS);
        }
        if (friendApplyMapper.selectPending(currentId, toUserId) != null) {
            throw new BusinessException(ErrorCode.FRIEND_REQUEST_ALREADY_SENT);
        }
        if (friendApplyMapper.selectPending(toUserId, currentId) != null) {
            throw new BusinessException(ErrorCode.FRIEND_REQUEST_INCOMING_PENDING);
        }

        LocalDateTime now = TimeUtils.now();
        FriendApply apply = new FriendApply();
        apply.setFromUserId(currentId);
        apply.setToUserId(toUserId);
        apply.setStatus(FriendApplyStatus.PENDING);
        apply.setCreatedAt(now);
        apply.setUpdatedAt(now);
        try {
            friendApplyMapper.insert(apply);
        } catch (DuplicateKeyException ex) {
            // 唯一待处理索引兜底：并发重复 PENDING → 40910（事务回滚，不留下半成品）
            throw new BusinessException(ErrorCode.FRIEND_REQUEST_ALREADY_SENT);
        }
        log.info("好友申请已发送 id={} from={} to={}", apply.getId(), currentId, toUserId);
        return userAssembler.toFriendApplyVO(apply, currentUser, target);
    }

    // ------------------------------------------------------------------ 同意 / 拒绝 / 撤销

    /**
     * 同意好友申请：仅接收方（否则 40321）；不存在 40410；非 PENDING 40913。
     * 条件更新 ACCEPTED 与双向关系写入在同一事务；INSERT IGNORE 幂等。
     */
    @Transactional
    public FriendApplyVO acceptRequest(LoginUser current, Long applyId) {
        FriendApply apply = lockApplyOrThrow(applyId);
        if (!Objects.equals(current.id(), apply.getToUserId())) {
            throw new BusinessException(ErrorCode.FRIEND_ACCEPT_FORBIDDEN);
        }
        if (apply.getStatus() != FriendApplyStatus.PENDING) {
            throw new BusinessException(ErrorCode.FRIEND_APPLY_ALREADY_HANDLED);
        }
        LocalDateTime now = TimeUtils.now();
        int updated = friendApplyMapper.updateStatusIfPending(apply.getId(), FriendApplyStatus.ACCEPTED.name(), now);
        if (updated != 1) {
            // 条件更新失败：并发下已被其他请求处理/撤销
            throw new BusinessException(ErrorCode.FRIEND_APPLY_ALREADY_HANDLED);
        }
        // 同一事务写 (from,to)、(to,from) 两行，created_at 相同；已是好友（历史竞态）时 INSERT IGNORE 幂等不报错
        friendRelationMapper.insertIgnorePair(apply.getFromUserId(), apply.getToUserId(), now);
        apply.setStatus(FriendApplyStatus.ACCEPTED);
        apply.setUpdatedAt(now);
        log.info("好友申请已同意 id={} from={} to={}", apply.getId(), apply.getFromUserId(), apply.getToUserId());
        return buildApplyVO(apply);
    }

    /** 拒绝好友申请：仅接收方（否则 40321）；不存在 40410；非 PENDING 40913；不写 friend_relation。 */
    @Transactional
    public FriendApplyVO rejectRequest(LoginUser current, Long applyId) {
        FriendApply apply = lockApplyOrThrow(applyId);
        if (!Objects.equals(current.id(), apply.getToUserId())) {
            throw new BusinessException(ErrorCode.FRIEND_ACCEPT_FORBIDDEN);
        }
        if (apply.getStatus() != FriendApplyStatus.PENDING) {
            throw new BusinessException(ErrorCode.FRIEND_APPLY_ALREADY_HANDLED);
        }
        LocalDateTime now = TimeUtils.now();
        int updated = friendApplyMapper.updateStatusIfPending(apply.getId(), FriendApplyStatus.REJECTED.name(), now);
        if (updated != 1) {
            throw new BusinessException(ErrorCode.FRIEND_APPLY_ALREADY_HANDLED);
        }
        apply.setStatus(FriendApplyStatus.REJECTED);
        apply.setUpdatedAt(now);
        log.info("好友申请已拒绝 id={} from={} to={}", apply.getId(), apply.getFromUserId(), apply.getToUserId());
        return buildApplyVO(apply);
    }

    /** 撤销好友申请：仅发送方（否则 40322）；不存在 40410；非 PENDING 40913；不写 friend_relation。 */
    @Transactional
    public FriendApplyVO cancelRequest(LoginUser current, Long applyId) {
        FriendApply apply = lockApplyOrThrow(applyId);
        if (!Objects.equals(current.id(), apply.getFromUserId())) {
            throw new BusinessException(ErrorCode.FRIEND_CANCEL_FORBIDDEN);
        }
        if (apply.getStatus() != FriendApplyStatus.PENDING) {
            throw new BusinessException(ErrorCode.FRIEND_APPLY_ALREADY_HANDLED);
        }
        LocalDateTime now = TimeUtils.now();
        int updated = friendApplyMapper.updateStatusIfPending(apply.getId(), FriendApplyStatus.CANCELLED.name(), now);
        if (updated != 1) {
            throw new BusinessException(ErrorCode.FRIEND_APPLY_ALREADY_HANDLED);
        }
        apply.setStatus(FriendApplyStatus.CANCELLED);
        apply.setUpdatedAt(now);
        log.info("好友申请已撤销 id={} from={} to={}", apply.getId(), apply.getFromUserId(), apply.getToUserId());
        return buildApplyVO(apply);
    }

    // ------------------------------------------------------------------ 删除好友

    /**
     * 删除好友：任意一方可删；单条 SQL 原子删除双向两行；一行都没删到（不是好友/自己/不存在/管理员）→ 40411。
     * 不删 friend_apply 历史、不删素材/账号；FRIENDS 权限因实时查 friend_relation 立即失效。
     */
    @Transactional
    public FriendDeleteResponse removeFriend(LoginUser current, Long userId) {
        if (userId == null || Objects.equals(current.id(), userId)) {
            throw new BusinessException(ErrorCode.FRIENDSHIP_NOT_FOUND);
        }
        int removed = friendRelationMapper.deletePairBoth(current.id(), userId);
        if (removed == 0) {
            throw new BusinessException(ErrorCode.FRIENDSHIP_NOT_FOUND);
        }
        log.info("好友关系已解除 userId={} friendId={} removedRows={}", current.id(), userId, removed);
        return new FriendDeleteResponse(userId);
    }

    // ------------------------------------------------------------------ internals

    /**
     * 严格解析 toUserId：只接受 JSON 整数（非字符串/小数/布尔/对象/空），且必须 > 0 且在 long 范围。
     * 任何不合法 → 40001 data.fieldErrors.toUserId（不静默强转/截断）。
     */
    private long parseToUserId(SendFriendRequest request) {
        JsonNode node = request == null ? null : request.getToUserId();
        if (node == null || node.isNull() || node.isMissingNode()) {
            throw BusinessException.validation("toUserId", "toUserId 不能为空");
        }
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw BusinessException.validation("toUserId", "toUserId 必须为正整数");
        }
        long value = node.longValue();
        if (value <= 0) {
            throw BusinessException.validation("toUserId", "toUserId 必须为正整数");
        }
        return value;
    }

    /** 锁定申请行；不存在 → 40410。 */
    private FriendApply lockApplyOrThrow(Long applyId) {
        FriendApply apply = applyId == null ? null : friendApplyMapper.selectByIdForUpdate(applyId);
        if (apply == null) {
            throw new BusinessException(ErrorCode.FRIEND_APPLY_NOT_FOUND);
        }
        return apply;
    }

    /** 同意/拒绝/撤销响应：使用当前申请状态与 from/to 用户摘要组装 FriendApplyVO（不泄露 email）。 */
    private FriendApplyVO buildApplyVO(FriendApply apply) {
        User fromUser = userMapper.selectById(apply.getFromUserId());
        User toUser = userMapper.selectById(apply.getToUserId());
        return userAssembler.toFriendApplyVO(apply, fromUser, toUser);
    }

    private Map<Long, User> loadUsers(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectByIds(new LinkedHashSet<>(userIds)).stream()
                .collect(Collectors.toMap(User::getId, user -> user, (first, second) -> first));
    }
}
