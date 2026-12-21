package com.aaalife.mapper;

import com.aaalife.domain.FriendApply;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * friend_apply 表的读写（第 2 期好友申请）。
 *
 * <p>状态机关键：accept/reject/cancel 先 {@code SELECT ... FOR UPDATE} 锁行并按契约顺序校验角色/状态，
 * 再用 {@code UPDATE ... WHERE id=? AND status='PENDING'} 条件更新（影响行数 0 → 40913），
 * 保证并发下只有一个操作成功。所有查询显式列出列（不取生成列 pending_slot）。</p>
 */
@Mapper
public interface FriendApplyMapper extends BaseMapper<FriendApply> {

    @Select("SELECT id, from_user_id, to_user_id, status, created_at, updated_at "
            + "FROM friend_apply WHERE id = #{id} LIMIT 1 FOR UPDATE")
    FriendApply selectByIdForUpdate(@Param("id") Long id);

    /** 指定方向是否存在 PENDING（不锁行；调用方在读取前已对双方用户行加锁/或在同一事务中）。 */
    @Select("SELECT id, from_user_id, to_user_id, status, created_at, updated_at "
            + "FROM friend_apply WHERE from_user_id = #{fromUserId} AND to_user_id = #{toUserId} "
            + "AND status = 'PENDING' ORDER BY created_at DESC, id DESC LIMIT 1")
    FriendApply selectPending(@Param("fromUserId") Long fromUserId, @Param("toUserId") Long toUserId);

    /** 我收到的待处理申请：to_user_id=当前用户 AND status=PENDING；按创建时间/id 倒序。 */
    @Select("SELECT id, from_user_id, to_user_id, status, created_at, updated_at "
            + "FROM friend_apply WHERE to_user_id = #{userId} AND status = 'PENDING' "
            + "ORDER BY created_at DESC, id DESC")
    List<FriendApply> selectPendingIncoming(@Param("userId") Long userId);

    /** 我发出的待处理申请：from_user_id=当前用户 AND status=PENDING；按创建时间/id 倒序。 */
    @Select("SELECT id, from_user_id, to_user_id, status, created_at, updated_at "
            + "FROM friend_apply WHERE from_user_id = #{userId} AND status = 'PENDING' "
            + "ORDER BY created_at DESC, id DESC")
    List<FriendApply> selectPendingOutgoing(@Param("userId") Long userId);

    /**
     * 条件状态流转：仅当当前仍为 PENDING 时更新为指定终态并写 updated_at。
     * @return 受影响行数；0 表示申请已被其他请求处理/撤销（→ 40913）
     */
    @Update("UPDATE friend_apply SET status = #{status}, updated_at = #{updatedAt} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int updateStatusIfPending(@Param("id") Long id, @Param("status") String status,
                              @Param("updatedAt") LocalDateTime updatedAt);
}
