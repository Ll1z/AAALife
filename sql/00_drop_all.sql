-- ============================================================================
-- 危险操作：删除 media_share 库中的全部业务表及数据，仅用于本地重新初始化。
-- 请勿在生产环境随意执行。执行后请重新运行 sql/01_schema.sql。
-- ============================================================================

USE `media_share`;
SET FOREIGN_KEY_CHECKS = 0;

DROP TABLE IF EXISTS `friend_relation`;
DROP TABLE IF EXISTS `friend_apply`;
DROP TABLE IF EXISTS `media`;
DROP TABLE IF EXISTS `email_verification_code`;
DROP TABLE IF EXISTS `user_refresh_token`;
DROP TABLE IF EXISTS `user`;

SET FOREIGN_KEY_CHECKS = 1;
