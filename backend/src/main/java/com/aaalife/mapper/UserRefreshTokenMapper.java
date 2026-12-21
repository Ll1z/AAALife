package com.aaalife.mapper;

import com.aaalife.domain.UserRefreshToken;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface UserRefreshTokenMapper extends BaseMapper<UserRefreshToken> {

    /** 刷新轮换时加行锁，避免并发重复使用同一个 Refresh Token。 */
    @Select("SELECT * FROM user_refresh_token WHERE token_hash = #{tokenHash} LIMIT 1 FOR UPDATE")
    UserRefreshToken selectByHashForUpdate(@Param("tokenHash") String tokenHash);

    @Select("SELECT * FROM user_refresh_token WHERE token_hash = #{tokenHash} LIMIT 1")
    UserRefreshToken selectByHash(@Param("tokenHash") String tokenHash);

    /** 仅当尚未撤销时置 revoked_at，返回受影响行数（0 表示已被撤销/并发失败）。 */
    @Update("UPDATE user_refresh_token SET revoked_at = #{revokedAt} WHERE id = #{id} AND revoked_at IS NULL")
    int revokeById(@Param("id") Long id, @Param("revokedAt") LocalDateTime revokedAt);

    @Update("UPDATE user_refresh_token SET revoked_at = #{revokedAt} WHERE user_id = #{userId} AND revoked_at IS NULL")
    int revokeAllByUserId(@Param("userId") Long userId, @Param("revokedAt") LocalDateTime revokedAt);
}
