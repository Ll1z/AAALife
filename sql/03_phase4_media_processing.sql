-- ============================================================================
-- 半亩 第 4 期 · 媒体压缩/转码流水线增量迁移（仅用于已按旧版 01_schema.sql 建过库的环境）
--
-- 变更：
--   media 增加处理状态与压缩结果元数据：
--     process_status / original_size / width / height / duration_ms /
--     process_error / processed_at / process_started_at
--   并增加 (process_status, id) 查询索引，供后台 worker 轮询 PENDING。
--
-- 说明：
--   - 新环境直接执行 sql/01_schema.sql 即可（已包含这些列），无需本脚本。
--   - 旧库请在停止后端后执行本脚本一次（执行前请备份）；本脚本不可重复执行。
--   - 已有行：process_status 列默认值 'READY'；随后把 original_size 回填为 file_size。
--   - 执行后重启后端；若存在遗留 PROCESSING 行，worker 启动时会自动重置为 PENDING。
-- ============================================================================

USE `media_share`;

ALTER TABLE `media`
  ADD COLUMN `process_status` ENUM('PENDING','PROCESSING','READY','FAILED') NOT NULL DEFAULT 'READY'
    COMMENT '第 4 期处理状态：PENDING待处理；PROCESSING处理中；READY可访问；FAILED处理失败（旧数据默认 READY）'
    AFTER `visibility`,
  ADD COLUMN `original_size` BIGINT UNSIGNED DEFAULT NULL
    COMMENT '上传原始文件大小（字节）；压缩/转码后 file_size 为新大小，此处保留原大小'
    AFTER `process_status`,
  ADD COLUMN `width` INT UNSIGNED DEFAULT NULL
    COMMENT '处理后媒体宽度（像素）；图片由 identify 获取，视频由 ffprobe 获取'
    AFTER `original_size`,
  ADD COLUMN `height` INT UNSIGNED DEFAULT NULL
    COMMENT '处理后媒体高度（像素）'
    AFTER `width`,
  ADD COLUMN `duration_ms` BIGINT UNSIGNED DEFAULT NULL
    COMMENT '视频时长（毫秒）；图片为 NULL'
    AFTER `height`,
  ADD COLUMN `process_error` VARCHAR(255) DEFAULT NULL
    COMMENT '处理失败时给用户/管理员看的简短安全文案（不暴露 stderr/路径）'
    AFTER `duration_ms`,
  ADD COLUMN `processed_at` DATETIME DEFAULT NULL
    COMMENT '处理完成/失败时间'
    AFTER `process_error`,
  ADD COLUMN `process_started_at` DATETIME DEFAULT NULL
    COMMENT 'worker 开始处理时间（用于诊断/启动恢复）'
    AFTER `processed_at`,
  ADD KEY `idx_media_process` (`process_status`, `id`);

-- 旧数据迁移语义：全部视为 READY，原始大小 = 当前文件大小。
UPDATE `media` SET `process_status` = 'READY' WHERE `process_status` IS NULL;
UPDATE `media` SET `original_size` = `file_size` WHERE `original_size` IS NULL;
