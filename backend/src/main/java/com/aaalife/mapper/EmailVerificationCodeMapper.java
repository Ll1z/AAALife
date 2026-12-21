package com.aaalife.mapper;

import com.aaalife.domain.EmailVerificationCode;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface EmailVerificationCodeMapper extends BaseMapper<EmailVerificationCode> {

    @Select("SELECT * FROM email_verification_code WHERE email = #{email} AND purpose = #{purpose} "
            + "ORDER BY created_at DESC, id DESC LIMIT 1 FOR UPDATE")
    EmailVerificationCode selectLatestForUpdate(@Param("email") String email, @Param("purpose") String purpose);

    @Select("SELECT * FROM email_verification_code WHERE email = #{email} AND purpose = #{purpose} "
            + "ORDER BY created_at DESC, id DESC LIMIT 1")
    EmailVerificationCode selectLatest(@Param("email") String email, @Param("purpose") String purpose);

    /** 重发新码前，把同一邮箱同一用途所有未使用旧码立即作废。 */
    @Update("UPDATE email_verification_code SET used_at = #{usedAt} "
            + "WHERE email = #{email} AND purpose = #{purpose} AND used_at IS NULL")
    int invalidateUnused(@Param("email") String email, @Param("purpose") String purpose,
                         @Param("usedAt") LocalDateTime usedAt);

    @Update("UPDATE email_verification_code SET used_at = #{usedAt} WHERE id = #{id} AND used_at IS NULL")
    int markUsedById(@Param("id") Long id, @Param("usedAt") LocalDateTime usedAt);
}
