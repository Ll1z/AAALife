package com.aaalife.mapper;

import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserMapper extends BaseMapper<User> {

    /**
     * 按用户名查用户。username 列使用 utf8mb4_0900_ai_ci：比较大小写不敏感，
     * 因此 Alice / alice 命中同一用户，返回实体保留数据库保存的注册时大小写。
     */
    default User selectByUsername(String username) {
        return selectOne(new LambdaQueryWrapper<User>().eq(User::getUsername, username));
    }

    default User selectByUsernameAndRole(String username, Role role) {
        return selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getUsername, username)
                .eq(User::getRole, role));
    }

    default User selectByEmail(String email) {
        return selectOne(new LambdaQueryWrapper<User>().eq(User::getEmail, email));
    }

    default User selectByEmailAndRole(String email, Role role) {
        return selectOne(new LambdaQueryWrapper<User>()
                .eq(User::getEmail, email)
                .eq(User::getRole, role));
    }

    default boolean existsByUsername(String username) {
        return selectCount(new LambdaQueryWrapper<User>().eq(User::getUsername, username)) > 0;
    }

    default boolean existsByEmail(String email) {
        return selectCount(new LambdaQueryWrapper<User>().eq(User::getEmail, email)) > 0;
    }

    default long countAdmins() {
        return selectCount(new LambdaQueryWrapper<User>().eq(User::getRole, Role.ADMIN));
    }

    /**
     * 原子递增 Access Token 版本号（M-02）：退出 / 改密 / 重置时调用。
     * 必须放在事务中与撤销 Refresh 等操作一起提交；SQL 级别 {@code token_version + 1} 避免读改写竞态。
     */
    @Update("UPDATE user SET token_version = token_version + 1 WHERE id = #{userId}")
    int incrementTokenVersion(@Param("userId") Long userId);

    /**
     * 按主键锁定用户行（第 2 期好友并发控制）：发送好友申请时按 id 升序锁双方用户行，
     * 串行化 A→B 与 B→A 的并发申请，保证不会同时存在两个方向的 PENDING。
     * 必须在事务中调用；显式列清单（不取生成列 admin_slot）。
     */
    @Select("SELECT id, username, password_hash, nickname, email, email_verified_at, avatar_path, bio, role, "
            + "token_version, created_at, updated_at FROM user WHERE id = #{id} FOR UPDATE")
    User selectByIdForUpdate(@Param("id") Long id);
}
