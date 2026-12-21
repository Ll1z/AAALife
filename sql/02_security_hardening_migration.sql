-- ============================================================================
-- AAALife 第 1 期 · 安全整改增量迁移（仅用于“已按旧版 01_schema.sql 建过库”的环境）
--
-- 对应独立安全审查发现：
--   H-01  user.email / email_verification_code.email 由 utf8mb4_0900_ai_ci 改为
--         utf8mb4_bin 精确比较，防止用重音等价邮箱命中他人账号并接管。
--   M-02  user 增加 token_version：Access JWT 带版本号；退出 / 改密 / 重置时
--         递增，使已签发的旧 Access Token 立即失效。
--
-- 新环境直接执行 sql/01_schema.sql 即可，无需本脚本。
-- 执行前请备份；执行一次即可。
-- ============================================================================

USE `media_share`;

ALTER TABLE `user`
  MODIFY COLUMN `email` VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL
    COMMENT '邮箱：普通用户注册时必填且唯一；管理员可为空。使用 utf8mb4_bin 精确比较（重音/大小写敏感），应用层统一 NFKC + 小写后存储；禁止用等价重音邮箱命中他人账号',
  ADD COLUMN `token_version` INT UNSIGNED NOT NULL DEFAULT 0
    COMMENT 'Access Token 版本号：退出/改密/重置密码时 +1，旧 Access Token 立即失效（安全审查 M-02）'
    AFTER `role`;

ALTER TABLE `email_verification_code`
  MODIFY COLUMN `email` VARCHAR(254) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL
    COMMENT '接收验证码的邮箱（精确比较；与 user.email 同一规范化语义）';
