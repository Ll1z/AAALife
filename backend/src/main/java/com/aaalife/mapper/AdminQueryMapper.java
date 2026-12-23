package com.aaalife.mapper;

import com.aaalife.domain.FriendApplyStatus;
import com.aaalife.domain.MediaKind;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.domain.Role;
import com.aaalife.domain.Visibility;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 第 3 期管理员只读查询（docs/13 §3；全部只 SELECT）。
 *
 * <p>说明：
 * - 使用显式列清单，不读取 password_hash / token_version / storage_key / avatar_path 到响应层；
 *   仅列清单聚合行内部携带 avatar_path 用于计算头像 URL（不经 VO 输出）。
 * - keyword 参数由 AdminService 先 trim/长度校验，再转义字面量（%、_、\）后传入；
 *   SQL 用 CONCAT('%', #{kw}, '%') 做包含匹配（MySQL LIKE 默认转义符为反斜杠）。
 * - 分页用 count + LIMIT offset,size 显式实现；空结果由 service 输出 totalPages=0。
 * - 好友对只取 friend_relation.user_id &lt; friend_id 的一行（每对唯一）。
 * - 所有排序与 docs/13 一致：users/media/friends/friend-applies 按 created_at DESC, id DESC
 *   （media sort=OLDEST 时为 ASC, ASC）。
 */
@Mapper
public interface AdminQueryMapper {

    // ------------------------------------------------------------------ 总览（全表计数）

    @Select("SELECT COUNT(*) FROM user")
    long countUsers();

    @Select("SELECT COUNT(*) FROM user WHERE role = 'USER'")
    long countRegularUsers();

    @Select("SELECT COUNT(*) FROM user WHERE role = 'ADMIN'")
    long countAdminUsers();

    @Select("SELECT COUNT(*) FROM user WHERE created_at >= #{since}")
    long countUsersCreatedSince(@Param("since") LocalDateTime since);

    @Select("SELECT COUNT(*) FROM media")
    long countMedia();

    @Select("SELECT COUNT(*) FROM media WHERE media_type = 'IMAGE'")
    long countImageMedia();

    @Select("SELECT COUNT(*) FROM media WHERE media_type = 'VIDEO'")
    long countVideoMedia();

    @Select("SELECT CAST(COALESCE(SUM(file_size "
            + "+ CASE WHEN playback_key IS NOT NULL AND playback_key <> storage_key THEN COALESCE(playback_size, 0) ELSE 0 END "
            + "+ COALESCE(cover_size, 0)), 0) AS SIGNED) FROM media")
    long sumMediaBytes();

    @Select("SELECT COUNT(*) FROM media WHERE visibility = 'PUBLIC'")
    long countPublicMedia();

    @Select("SELECT COUNT(*) FROM media WHERE visibility = 'FRIENDS'")
    long countFriendsMedia();

    @Select("SELECT COUNT(*) FROM media WHERE visibility = 'PRIVATE'")
    long countPrivateMedia();

    @Select("SELECT COUNT(*) FROM friend_relation WHERE user_id < friend_id")
    long countFriendPairs();

    @Select("SELECT COUNT(*) FROM friend_apply")
    long countFriendApplies();

    @Select("SELECT COUNT(*) FROM friend_apply WHERE status = 'PENDING'")
    long countPendingFriendApplies();

    // ------------------------------------------------------------------ 用户总览

    @Data
    class UserRow {
        private Long id;
        private String username;
        private String nickname;
        private String email;
        private Role role;
        private String bio;
        private String avatarPath;
        private LocalDateTime createdAt;
        private Long mediaCount;
        private Long friendCount;
    }

    @Select({
            "<script>",
            "SELECT u.id, u.username, u.nickname, u.email, u.role, u.bio, u.avatar_path, u.created_at,",
            "  (SELECT COUNT(*) FROM media m WHERE m.user_id = u.id) AS media_count,",
            "  (SELECT COUNT(*) FROM friend_relation fr WHERE fr.user_id = u.id) AS friend_count",
            "FROM user u",
            "<where>",
            "  <if test=\"kw != null\">AND (u.username LIKE CONCAT('%', #{kw}, '%') OR u.nickname LIKE CONCAT('%', #{kw}, '%') OR u.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "</where>",
            "ORDER BY u.created_at DESC, u.id DESC",
            "LIMIT #{offset}, #{limit}",
            "</script>"
    })
    List<UserRow> selectAdminUsers(@Param("kw") String kw, @Param("offset") long offset,
                                   @Param("limit") int limit);

    @Select({
            "<script>",
            "SELECT COUNT(*) FROM user u",
            "<where>",
            "  <if test=\"kw != null\">AND (u.username LIKE CONCAT('%', #{kw}, '%') OR u.nickname LIKE CONCAT('%', #{kw}, '%') OR u.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "</where>",
            "</script>"
    })
    long countAdminUsersFiltered(@Param("kw") String kw);

    // ------------------------------------------------------------------ 全部素材（含 PRIVATE）

    @Data
    class MediaRow {
        private Long id;
        private Long ownerId;
        private String ownerUsername;
        private String ownerNickname;
        private String ownerEmail;
        private String ownerAvatarPath;
        private String title;
        private String description;
        private MediaKind mediaType;
        private String originalName;
        private String mimeType;
        private Long fileSize;
        private Visibility visibility;
        private ProcessStatus processStatus;
        private Long originalSize;
        private Integer width;
        private Integer height;
        private Long durationMs;
        private String processError;
        private LocalDateTime processedAt;
        private String playbackKey;
        private Long playbackSize;
        private Integer playbackWidth;
        private Integer playbackHeight;
        private String coverKey;
        private Long coverSize;
        private String coverMime;
        private Integer coverWidth;
        private Integer coverHeight;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }

    String MEDIA_SELECT = "SELECT m.id AS id, m.title AS title, m.description AS description, "
            + "m.media_type AS media_type, m.original_name AS original_name, m.mime_type AS mime_type, "
            + "m.file_size AS file_size, m.visibility AS visibility, m.created_at AS created_at, "
            + "m.updated_at AS updated_at, "
            + "m.process_status AS process_status, m.original_size AS original_size, "
            + "m.width AS width, m.height AS height, m.duration_ms AS duration_ms, "
            + "m.process_error AS process_error, m.processed_at AS processed_at, "
            + "m.playback_key AS playback_key, m.playback_size AS playback_size, "
            + "m.playback_width AS playback_width, m.playback_height AS playback_height, "
            + "m.cover_key AS cover_key, m.cover_size AS cover_size, m.cover_mime AS cover_mime, "
            + "m.cover_width AS cover_width, m.cover_height AS cover_height, "
            + "u.id AS owner_id, u.username AS owner_username, u.nickname AS owner_nickname, "
            + "u.email AS owner_email, u.avatar_path AS owner_avatar_path "
            + "FROM media m JOIN user u ON u.id = m.user_id ";

    @Select({
            "<script>",
            MEDIA_SELECT,
            "<where>",
            "  <if test=\"kw != null\">AND (m.title LIKE CONCAT('%', #{kw}, '%') OR m.description LIKE CONCAT('%', #{kw}, '%') OR m.original_name LIKE CONCAT('%', #{kw}, '%') OR u.username LIKE CONCAT('%', #{kw}, '%') OR u.nickname LIKE CONCAT('%', #{kw}, '%') OR u.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "  <if test=\"userId != null\">AND m.user_id = #{userId}</if>",
            "  <if test=\"visibility != null\">AND m.visibility = #{visibility}</if>",
            "  <if test=\"mediaType != null\">AND m.media_type = #{mediaType}</if>",
            "</where>",
            "<choose>",
            "  <when test=\"oldest\">ORDER BY m.created_at ASC, m.id ASC</when>",
            "  <otherwise>ORDER BY m.created_at DESC, m.id DESC</otherwise>",
            "</choose>",
            "LIMIT #{offset}, #{limit}",
            "</script>"
    })
    List<MediaRow> selectAdminMedia(@Param("kw") String kw, @Param("userId") Long userId,
                                    @Param("visibility") String visibility, @Param("mediaType") String mediaType,
                                    @Param("oldest") boolean oldest, @Param("offset") long offset,
                                    @Param("limit") int limit);

    @Select({
            "<script>",
            "SELECT COUNT(*) FROM media m JOIN user u ON u.id = m.user_id",
            "<where>",
            "  <if test=\"kw != null\">AND (m.title LIKE CONCAT('%', #{kw}, '%') OR m.description LIKE CONCAT('%', #{kw}, '%') OR m.original_name LIKE CONCAT('%', #{kw}, '%') OR u.username LIKE CONCAT('%', #{kw}, '%') OR u.nickname LIKE CONCAT('%', #{kw}, '%') OR u.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "  <if test=\"userId != null\">AND m.user_id = #{userId}</if>",
            "  <if test=\"visibility != null\">AND m.visibility = #{visibility}</if>",
            "  <if test=\"mediaType != null\">AND m.media_type = #{mediaType}</if>",
            "</where>",
            "</script>"
    })
    long countAdminMedia(@Param("kw") String kw, @Param("userId") Long userId,
                         @Param("visibility") String visibility, @Param("mediaType") String mediaType);

    @Select(MEDIA_SELECT + "WHERE m.id = #{id}")
    MediaRow selectAdminMediaById(@Param("id") Long id);

    // ------------------------------------------------------------------ 好友关系（每对唯一）

    @Data
    class FriendRow {
        private Long id;
        private Long userAId;
        private String userAUsername;
        private String userANickname;
        private String userAEmail;
        private String userAAvatarPath;
        private Long userBId;
        private String userBUsername;
        private String userBNickname;
        private String userBEmail;
        private String userBAvatarPath;
        private LocalDateTime createdAt;
    }

    @Select({
            "<script>",
            "SELECT fr.id AS id, fr.created_at AS created_at,",
            "  ua.id AS user_a_id, ua.username AS user_a_username, ua.nickname AS user_a_nickname, ua.email AS user_a_email, ua.avatar_path AS user_a_avatar_path,",
            "  ub.id AS user_b_id, ub.username AS user_b_username, ub.nickname AS user_b_nickname, ub.email AS user_b_email, ub.avatar_path AS user_b_avatar_path",
            "FROM friend_relation fr",
            "JOIN user ua ON ua.id = fr.user_id",
            "JOIN user ub ON ub.id = fr.friend_id",
            "WHERE fr.user_id &lt; fr.friend_id",
            "<if test=\"kw != null\">AND (ua.username LIKE CONCAT('%', #{kw}, '%') OR ua.nickname LIKE CONCAT('%', #{kw}, '%') OR ua.email LIKE CONCAT('%', #{kw}, '%') OR ub.username LIKE CONCAT('%', #{kw}, '%') OR ub.nickname LIKE CONCAT('%', #{kw}, '%') OR ub.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "ORDER BY fr.created_at DESC, fr.id DESC",
            "LIMIT #{offset}, #{limit}",
            "</script>"
    })
    List<FriendRow> selectAdminFriends(@Param("kw") String kw, @Param("offset") long offset,
                                       @Param("limit") int limit);

    @Select({
            "<script>",
            "SELECT COUNT(*) FROM friend_relation fr",
            "JOIN user ua ON ua.id = fr.user_id",
            "JOIN user ub ON ub.id = fr.friend_id",
            "WHERE fr.user_id &lt; fr.friend_id",
            "<if test=\"kw != null\">AND (ua.username LIKE CONCAT('%', #{kw}, '%') OR ua.nickname LIKE CONCAT('%', #{kw}, '%') OR ua.email LIKE CONCAT('%', #{kw}, '%') OR ub.username LIKE CONCAT('%', #{kw}, '%') OR ub.nickname LIKE CONCAT('%', #{kw}, '%') OR ub.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "</script>"
    })
    long countAdminFriends(@Param("kw") String kw);

    // ------------------------------------------------------------------ 好友申请（全部历史状态）

    @Data
    class FriendApplyRow {
        private Long id;
        private FriendApplyStatus status;
        private Long fromId;
        private String fromUsername;
        private String fromNickname;
        private String fromEmail;
        private String fromAvatarPath;
        private Long toId;
        private String toUsername;
        private String toNickname;
        private String toEmail;
        private String toAvatarPath;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }

    @Select({
            "<script>",
            "SELECT fa.id AS id, fa.status AS status, fa.created_at AS created_at, fa.updated_at AS updated_at,",
            "  uf.id AS from_id, uf.username AS from_username, uf.nickname AS from_nickname, uf.email AS from_email, uf.avatar_path AS from_avatar_path,",
            "  ut.id AS to_id, ut.username AS to_username, ut.nickname AS to_nickname, ut.email AS to_email, ut.avatar_path AS to_avatar_path",
            "FROM friend_apply fa",
            "JOIN user uf ON uf.id = fa.from_user_id",
            "JOIN user ut ON ut.id = fa.to_user_id",
            "<where>",
            "  <if test=\"kw != null\">AND (uf.username LIKE CONCAT('%', #{kw}, '%') OR uf.nickname LIKE CONCAT('%', #{kw}, '%') OR uf.email LIKE CONCAT('%', #{kw}, '%') OR ut.username LIKE CONCAT('%', #{kw}, '%') OR ut.nickname LIKE CONCAT('%', #{kw}, '%') OR ut.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "  <if test=\"status != null\">AND fa.status = #{status}</if>",
            "</where>",
            "ORDER BY fa.created_at DESC, fa.id DESC",
            "LIMIT #{offset}, #{limit}",
            "</script>"
    })
    List<FriendApplyRow> selectAdminFriendApplies(@Param("kw") String kw, @Param("status") String status,
                                                  @Param("offset") long offset, @Param("limit") int limit);

    @Select({
            "<script>",
            "SELECT COUNT(*) FROM friend_apply fa",
            "JOIN user uf ON uf.id = fa.from_user_id",
            "JOIN user ut ON ut.id = fa.to_user_id",
            "<where>",
            "  <if test=\"kw != null\">AND (uf.username LIKE CONCAT('%', #{kw}, '%') OR uf.nickname LIKE CONCAT('%', #{kw}, '%') OR uf.email LIKE CONCAT('%', #{kw}, '%') OR ut.username LIKE CONCAT('%', #{kw}, '%') OR ut.nickname LIKE CONCAT('%', #{kw}, '%') OR ut.email LIKE CONCAT('%', #{kw}, '%'))</if>",
            "  <if test=\"status != null\">AND fa.status = #{status}</if>",
            "</where>",
            "</script>"
    })
    long countAdminFriendApplies(@Param("kw") String kw, @Param("status") String status);
}
