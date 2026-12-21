package com.aaalife.mapper;

import com.aaalife.domain.FriendRelation;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface FriendRelationMapper extends BaseMapper<FriendRelation> {

    /** 好友判断唯一依据：存在 (viewer, owner) 这一行（命中 uk_friend_relation_pair）。 */
    @Select("SELECT COUNT(*) FROM friend_relation WHERE user_id = #{viewerId} AND friend_id = #{ownerId}")
    int countRelation(@Param("viewerId") Long viewerId, @Param("ownerId") Long ownerId);

    /** 查单条好友关系（含 created_at，用于 FRIEND 状态与 becameFriendsAt）。 */
    @Select("SELECT id, user_id, friend_id, created_at FROM friend_relation "
            + "WHERE user_id = #{userId} AND friend_id = #{friendId} LIMIT 1")
    FriendRelation selectRelation(@Param("userId") Long userId, @Param("friendId") Long friendId);

    /** 当前用户的好友关系列表：按成为好友时间倒序，同一时间按 id 倒序（docs/10 §3.1）。 */
    @Select("SELECT id, user_id, friend_id, created_at FROM friend_relation "
            + "WHERE user_id = #{userId} ORDER BY created_at DESC, id DESC")
    List<FriendRelation> selectByUserIdOrdered(@Param("userId") Long userId);

    /**
     * 同一事务写入双向两行（两行 created_at 相同）。
     * INSERT IGNORE 幂等：历史竞态下若其中一行已存在则忽略，不报错、不产生重复行。
     */
    @Insert("INSERT IGNORE INTO friend_relation (user_id, friend_id, created_at) "
            + "VALUES (#{userIdA}, #{userIdB}, #{createdAt}), (#{userIdB}, #{userIdA}, #{createdAt})")
    int insertIgnorePair(@Param("userIdA") Long userIdA, @Param("userIdB") Long userIdB,
                         @Param("createdAt") LocalDateTime createdAt);

    /**
     * 删除 (userIdA,userIdB) 与 (userIdB,userIdA) 两行（单条 SQL 原子执行）。
     * 返回实际删除行数：0 表示不是好友（含目标不存在/管理员/自己）；>0 即删除成功。
     */
    @Delete("DELETE FROM friend_relation WHERE (user_id = #{userIdA} AND friend_id = #{userIdB}) "
            + "OR (user_id = #{userIdB} AND friend_id = #{userIdA})")
    int deletePairBoth(@Param("userIdA") Long userIdA, @Param("userIdB") Long userIdB);
}
