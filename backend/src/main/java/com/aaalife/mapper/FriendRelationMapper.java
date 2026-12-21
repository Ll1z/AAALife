package com.aaalife.mapper;

import com.aaalife.domain.FriendRelation;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface FriendRelationMapper extends BaseMapper<FriendRelation> {

    /** 好友判断唯一依据：存在 (viewer, owner) 这一行（命中 uk_friend_relation_pair）。 */
    @Select("SELECT COUNT(*) FROM friend_relation WHERE user_id = #{viewerId} AND friend_id = #{ownerId}")
    int countRelation(@Param("viewerId") Long viewerId, @Param("ownerId") Long ownerId);
}
