-- ============================================================================
-- 半亩 多媒体分享 Web 应用 · 全量数据库初始化脚本
-- 适用版本：MySQL 8.0+（InnoDB / utf8mb4）
--
-- 表清单：
--   user                    用户表（普通用户 + 唯一超级管理员）
--   user_refresh_token      Refresh Token 持久化表（JWT 过期刷新 / 退出失效）
--   email_verification_code 邮箱验证码表（注册验证 / 重置密码）
--   media                   多媒体资源表（图片 / 视频，权限绑定单条资源）
--   friend_apply            好友申请表（申请、撤销、同意、拒绝）
--   friend_relation         好友关系表（双向关系存两行，事务写入）
--
-- 第 4 期：media 增加异步压缩/转码流水线字段（process_status / original_size / width / height /
--   duration_ms / process_error / processed_at / process_started_at）。新库直接执行本脚本即可；
--   旧库请执行 sql/03_phase4_media_processing.sql 增量迁移。
--
-- 说明：
--   1. 第 1 期实际启用 user / user_refresh_token / email_verification_code / media；
--      friend_apply、friend_relation 在第 1 期仅建表，权限判断已读取 friend_relation，
--      好友申请相关接口在第 2 期交付。
--   2. 所有时间字段统一使用 DATETIME，由应用与数据库按 Asia/Shanghai 时区写入。
--   3. 执行方式：
--      mysql -h127.0.0.1 -P3306 -uroot -p --default-character-set=utf8mb4 < sql/01_schema.sql
--   4. 重置数据库可先执行 sql/00_drop_all.sql（会删除全部表与数据，请谨慎）。
-- ============================================================================

CREATE DATABASE IF NOT EXISTS `media_share`
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;

USE `media_share`;
SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. 用户表
--    · 普通用户由注册接口创建，role 固定为 USER，任何接口都不允许传入/修改 role。
--    · 超级管理员由启动时的环境变量初始化（见后端 AdminInitializer），仅 1 个。
--    · admin_slot 为生成列：ADMIN 时为 1，其余为 NULL；配合唯一索引，
--      由数据库层再次保证“全平台最多一个管理员”。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '用户ID（主键）',
  `username`          VARCHAR(20)  NOT NULL COMMENT '登录用户名：3-20位字母/数字/下划线；保留注册时的字母大小写，唯一（列 utf8mb4_0900_ai_ci → 大小写不敏感：Alice 与 alice 视为同一用户名），注册后不可修改',
  `password_hash`     VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希（禁止存明文）',
  `nickname`          VARCHAR(30)  NOT NULL COMMENT '昵称',
  `email`             VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '邮箱：普通用户注册时必填且唯一；管理员可为空。使用 utf8mb4_bin 精确比较（重音/大小写敏感），应用层统一 NFKC + 小写后存储；禁止用等价重音邮箱命中他人账号',
  `email_verified_at` DATETIME     DEFAULT NULL COMMENT '邮箱验证通过时间',
  `avatar_path`       VARCHAR(255) DEFAULT NULL COMMENT '头像相对存储路径（服务器内部字段，不对外暴露）',
  `bio`               VARCHAR(500) NOT NULL DEFAULT '' COMMENT '个人简介',
  `role`              ENUM('USER','ADMIN') NOT NULL DEFAULT 'USER' COMMENT '角色：USER普通用户；ADMIN超级管理员',
  `token_version`     INT UNSIGNED NOT NULL DEFAULT 0 COMMENT 'Access Token 版本号：退出/改密/重置密码时 +1，旧 Access Token 立即失效（安全审查 M-02）',
  `admin_slot`        TINYINT GENERATED ALWAYS AS (CASE WHEN `role` = 'ADMIN' THEN 1 ELSE NULL END) STORED COMMENT '管理员唯一占位：ADMIN=1，其他=NULL，配合唯一索引保证最多一个管理员',
  `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '注册时间',
  `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_username` (`username`),
  UNIQUE KEY `uk_user_email` (`email`),
  UNIQUE KEY `uk_user_admin_slot` (`admin_slot`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '用户表（普通用户 + 内置唯一超级管理员）';

-- ----------------------------------------------------------------------------
-- 2. Refresh Token 表
--    · Access Token 为短效 JWT（30 分钟），不落库；Refresh Token 为 7 天 JWT，
--      数据库只保存其 SHA-256 摘要，用于刷新轮换、退出登录、改密码后的主动失效。
--    · 不保存 Token 明文；Token 被撤销后 revoked_at 写时间，刷新接口会拒绝。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_refresh_token` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id`    BIGINT UNSIGNED NOT NULL COMMENT '所属用户ID',
  `token_hash` CHAR(64)        NOT NULL COMMENT 'Refresh Token 的 SHA-256 十六进制摘要，不存明文',
  `expires_at` DATETIME        NOT NULL COMMENT '过期时间（签发后 7 天）',
  `revoked_at` DATETIME        DEFAULT NULL COMMENT '撤销时间；NULL 表示仍有效',
  `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '签发时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refresh_token_hash` (`token_hash`),
  KEY `idx_refresh_token_user` (`user_id`, `revoked_at`),
  KEY `idx_refresh_token_expires` (`expires_at`),
  CONSTRAINT `fk_refresh_token_user`
    FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Refresh Token 持久化表（JWT 刷新与注销）';

-- ----------------------------------------------------------------------------
-- 3. 邮箱验证码表
--    · 用途：REGISTER（注册邮箱验证）/ RESET_PASSWORD（忘记密码重置）。
--    · 验证码为 6 位数字，仅保存 BCrypt 哈希；10 分钟有效、一次性使用、
--      最多尝试 5 次；同一邮箱同一用途 60 秒内不重复发送。
--    · 发送新码时旧码立即作废（used_at 置为当前时间）。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `email_verification_code` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `email`      VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '接收验证码的邮箱（精确比较；与 user.email 同一规范化语义）',
  `purpose`    ENUM('REGISTER','RESET_PASSWORD') NOT NULL COMMENT '用途：REGISTER注册验证；RESET_PASSWORD重置密码',
  `code_hash`  VARCHAR(100)    NOT NULL COMMENT '6位验证码的 BCrypt 哈希',
  `expires_at` DATETIME        NOT NULL COMMENT '过期时间（签发后 10 分钟）',
  `attempts`   TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已尝试验证次数（最多 5 次）',
  `used_at`    DATETIME        DEFAULT NULL COMMENT '使用/作废时间；NULL 表示未使用',
  `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发送时间',
  PRIMARY KEY (`id`),
  KEY `idx_email_code_lookup` (`email`, `purpose`, `created_at`),
  KEY `idx_email_code_expires` (`expires_at`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '邮箱验证码表（注册 / 重置密码）';

-- ----------------------------------------------------------------------------
-- 4. 多媒体资源表
--    · 权限绑定在单条资源：visibility = PUBLIC / FRIENDS / PRIVATE。
--    · 文件本身不在可猜测的静态目录直接暴露，只保存相对 storage_key；
--      读取/播放/下载都必须先经过后端统一权限函数。
--    · 索引覆盖：按用户主页+上传时间排序、按可见范围过滤、按类型筛选。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `media` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '资源ID（主键）',
  `user_id`       BIGINT UNSIGNED NOT NULL COMMENT '上传者用户ID（资源归属）',
  `title`         VARCHAR(100)    NOT NULL COMMENT '素材标题（上传时未填则默认取原文件名）',
  `description`   VARCHAR(500)    NOT NULL DEFAULT '' COMMENT '素材描述（选填）',
  `media_type`    ENUM('IMAGE','VIDEO') NOT NULL COMMENT '资源类型：IMAGE图片；VIDEO视频',
  `original_name` VARCHAR(255)    NOT NULL COMMENT '上传时的原始文件名（仅用于展示与下载命名）',
  `storage_key`   VARCHAR(255)    NOT NULL COMMENT '相对存储路径：{userId}/{uuid}.{ext}，不对外暴露',
  `mime_type`     VARCHAR(100)    NOT NULL COMMENT '服务端校验通过后的标准 MIME 类型',
  `file_size`     BIGINT UNSIGNED NOT NULL COMMENT '文件大小（字节）',
  `visibility`    ENUM('PUBLIC','FRIENDS','PRIVATE') NOT NULL COMMENT '可见范围：PUBLIC公开；FRIENDS仅好友可见；PRIVATE仅自己可见',
  `process_status` ENUM('PENDING','PROCESSING','READY','FAILED') NOT NULL DEFAULT 'READY' COMMENT '第 4 期处理状态：PENDING待处理；PROCESSING处理中；READY可访问；FAILED处理失败（旧数据默认 READY）',
  `original_size` BIGINT UNSIGNED DEFAULT NULL COMMENT '上传原始文件大小（字节）；压缩/转码后 file_size 为新大小，此处保留原大小',
  `width`         INT UNSIGNED DEFAULT NULL COMMENT '处理后媒体宽度（像素）；图片由 identify 获取，视频由 ffprobe 获取',
  `height`        INT UNSIGNED DEFAULT NULL COMMENT '处理后媒体高度（像素）',
  `duration_ms`   BIGINT UNSIGNED DEFAULT NULL COMMENT '视频时长（毫秒）；图片为 NULL',
  `process_error` VARCHAR(255) DEFAULT NULL COMMENT '处理失败时给用户/管理员看的简短安全文案（不暴露 stderr/路径）',
  `processed_at`  DATETIME DEFAULT NULL COMMENT '处理完成/失败时间',
  `process_started_at` DATETIME DEFAULT NULL COMMENT 'worker 开始处理时间（用于诊断/启动恢复）',
  `playback_key`  VARCHAR(255) DEFAULT NULL COMMENT '第 4b 期：默认播放流相对 storage key（可等于 storage_key 表示复用主文件；旧行 NULL）',
  `playback_size` BIGINT UNSIGNED DEFAULT NULL COMMENT '默认播放流文件大小（字节）；复用主文件时 = file_size；无播放版 NULL',
  `playback_width` INT UNSIGNED DEFAULT NULL COMMENT '默认播放流宽度（像素）；复用主文件时 = 主文件宽度',
  `playback_height` INT UNSIGNED DEFAULT NULL COMMENT '默认播放流高度（像素）',
  `cover_key`     VARCHAR(255) DEFAULT NULL COMMENT '第 4b 期：封面 JPG 独立相对 storage key（旧行 NULL，无封面）',
  `cover_size`    BIGINT UNSIGNED DEFAULT NULL COMMENT '封面文件大小（字节）',
  `cover_mime`    VARCHAR(64) DEFAULT NULL COMMENT '封面 MIME（统一 image/jpeg）',
  `cover_width`   INT UNSIGNED DEFAULT NULL COMMENT '封面宽度（像素，≤640）',
  `cover_height`  INT UNSIGNED DEFAULT NULL COMMENT '封面高度（像素，≤640）',
  `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上传时间（列表按此排序）',
  `updated_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后修改时间（权限/标题/描述变更）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_media_storage_key` (`storage_key`),
  KEY `idx_media_user_created` (`user_id`, `created_at`),
  KEY `idx_media_user_visibility_created` (`user_id`, `visibility`, `created_at`),
  KEY `idx_media_user_type_created` (`user_id`, `media_type`, `created_at`),
  KEY `idx_media_created` (`created_at`),
  KEY `idx_media_process` (`process_status`, `id`),
  CONSTRAINT `fk_media_user`
    FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE RESTRICT
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '多媒体资源表（图片 / 视频，权限绑定单条资源）';

-- ----------------------------------------------------------------------------
-- 5. 好友申请表
--    · 每次申请一条记录，保留历史（PENDING / ACCEPTED / REJECTED / CANCELLED）。
--    · pending_slot 为生成列：仅 PENDING 状态为 1；配合 (from,to,pending_slot)
--      唯一索引，保证同一方向同时只有一条待处理申请，同时允许被拒/撤销后重新申请。
--    · 只有 to_user_id 能同意或拒绝；只有 from_user_id 能撤销。
--    · 同意后在同一事务内：申请置 ACCEPTED + 向 friend_relation 写双向两行。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `friend_apply` (
  `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '申请ID（主键）',
  `from_user_id` BIGINT UNSIGNED NOT NULL COMMENT '申请人用户ID',
  `to_user_id`   BIGINT UNSIGNED NOT NULL COMMENT '被申请人用户ID',
  `status`       ENUM('PENDING','ACCEPTED','REJECTED','CANCELLED') NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING待处理；ACCEPTED已同意；REJECTED已拒绝；CANCELLED已撤销',
  `pending_slot` TINYINT GENERATED ALWAYS AS (CASE WHEN `status` = 'PENDING' THEN 1 ELSE NULL END) STORED COMMENT '待处理占位：PENDING=1，其他=NULL，保证同方向最多一条待处理申请',
  `created_at`   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '申请时间',
  `updated_at`   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '状态更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_friend_apply_pending` (`from_user_id`, `to_user_id`, `pending_slot`),
  KEY `idx_friend_apply_to` (`to_user_id`, `status`, `created_at`),
  KEY `idx_friend_apply_from` (`from_user_id`, `status`, `created_at`),
  CONSTRAINT `ck_friend_apply_not_self` CHECK (`from_user_id` <> `to_user_id`),
  CONSTRAINT `fk_friend_apply_from`
    FOREIGN KEY (`from_user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_friend_apply_to`
    FOREIGN KEY (`to_user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '好友申请表（申请 / 撤销 / 同意 / 拒绝）';

-- ----------------------------------------------------------------------------
-- 6. 好友关系表
--    · 采用“双向两行”存储：A 与 B 成为好友时，同一事务写入 (A,B)、(B,A) 两行；
--      删除好友时同一事务删除两行。
--    · “仅好友可见”的唯一判断依据：friend_relation 中存在 (查看者, 上传者) 这一行。
--      因此删除好友后，双方立即失去对 FRIENDS 素材的访问权。
--    · uk_friend_relation_pair 保证同一对关系不重复。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `friend_relation` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id`    BIGINT UNSIGNED NOT NULL COMMENT '关系持有方用户ID（“我的好友列表”按此列查询）',
  `friend_id`  BIGINT UNSIGNED NOT NULL COMMENT '好友用户ID',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '成为好友时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_friend_relation_pair` (`user_id`, `friend_id`),
  KEY `idx_friend_relation_friend` (`friend_id`),
  CONSTRAINT `ck_friend_relation_not_self` CHECK (`user_id` <> `friend_id`),
  CONSTRAINT `fk_friend_relation_user`
    FOREIGN KEY (`user_id`) REFERENCES `user` (`id`) ON DELETE CASCADE,
  CONSTRAINT `fk_friend_relation_friend`
    FOREIGN KEY (`friend_id`) REFERENCES `user` (`id`) ON DELETE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '好友关系表（双向关系存两行，事务写入/删除）';
