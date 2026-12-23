-- ============================================================================
-- 半亩 第 4b 期 · 流畅播放版（720p≈1.5Mbps）+ 1080p 主文件 + 封面 + MOV/HEVC 增量迁移
--
-- 仅用于已执行过 sql/03_phase4_media_processing.sql 的旧库；新环境直接执行 sql/01_schema.sql 即可。
-- 执行前请备份；本脚本不可重复执行。
--
-- 变更（全部可 NULL，默认 NULL；不 UPDATE 任何旧行、不新增索引、不改旧列语义）：
--   media.playback_key / playback_size / playback_width / playback_height  默认播放流（可复用 storage_key）
--   media.cover_key / cover_size / cover_mime / cover_width / cover_height 封面（独立 JPEG 文件）
--
-- 说明：
--   - storage_key / file_size 仍是主文件（下载用；新视频=1080p 或合规原画质 remux）。
--   - playback_key 可等于 storage_key（main 已 ≤720p 且总码率 ≤1.5Mbps 时复用，不额外编码/存储）。
--   - 旧素材（含生产 id17/id18）全部保持 NULL；不重新处理、不改文件；worker 只处理 process_status=PENDING 的新上传。
--   - 现有 video/cover 字段仅新上传且 MEDIA_PROCESSING_ENABLED=true 时写入。
-- ============================================================================

USE `media_share`;

ALTER TABLE `media`
  ADD COLUMN `playback_key` VARCHAR(255) DEFAULT NULL
    COMMENT '第 4b 期：默认播放流相对 storage key（可等于 storage_key 表示复用主文件；旧行 NULL）'
    AFTER `process_started_at`,
  ADD COLUMN `playback_size` BIGINT UNSIGNED DEFAULT NULL
    COMMENT '默认播放流文件大小（字节）；复用主文件时 = file_size；无播放版 NULL'
    AFTER `playback_key`,
  ADD COLUMN `playback_width` INT UNSIGNED DEFAULT NULL
    COMMENT '默认播放流宽度（像素）；复用主文件时 = 主文件宽度'
    AFTER `playback_size`,
  ADD COLUMN `playback_height` INT UNSIGNED DEFAULT NULL
    COMMENT '默认播放流高度（像素）'
    AFTER `playback_width`,
  ADD COLUMN `cover_key` VARCHAR(255) DEFAULT NULL
    COMMENT '第 4b 期：封面 JPG 独立相对 storage key（旧行 NULL，无封面）'
    AFTER `playback_height`,
  ADD COLUMN `cover_size` BIGINT UNSIGNED DEFAULT NULL
    COMMENT '封面文件大小（字节）'
    AFTER `cover_key`,
  ADD COLUMN `cover_mime` VARCHAR(64) DEFAULT NULL
    COMMENT '封面 MIME（统一 image/jpeg）'
    AFTER `cover_size`,
  ADD COLUMN `cover_width` INT UNSIGNED DEFAULT NULL
    COMMENT '封面宽度（像素，≤640）'
    AFTER `cover_mime`,
  ADD COLUMN `cover_height` INT UNSIGNED DEFAULT NULL
    COMMENT '封面高度（像素，≤640）'
    AFTER `cover_width`;
