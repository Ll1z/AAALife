package com.aaalife.service;

import com.aaalife.common.TextUtils;
import com.aaalife.common.TimeUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.Media;
import com.aaalife.domain.MediaKind;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.mapper.MediaMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;

/**
 * 第 4 期媒体处理 worker（单机、进程内、轮询式）：
 * - 图片与视频各一个 @Scheduled 轮询方法（fixedDelay 串行）→ 单类型单并发、总并发 2；
 *   调度线程池大小 4（SchedulingConfig），长视频不会阻塞图片与告警检查；
 * - 启动：清理处理临时目录遗留文件；把上次进程遗留的 PROCESSING 重置为 PENDING；SMTP/处理开关关闭时不轮询；
 * - 每次用原子 UPDATE ... WHERE process_status='PENDING' 认领，再处理；成功后再次校验行存在/状态后替换文件并
 *   条件更新为 READY；失败写 FAILED + process_error（安全文案）并删除原文件；行被并发删除时安全退出并清理临时文件；
 * - 写回前重新查行（删除/编辑并发安全）；文件先替换、DB 后更新；更新未命中时删除刚写入的文件；
 * - 收到关闭中断时强杀 ffmpeg/convert 并保留 PROCESSING，下次启动恢复为 PENDING 重新处理。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaProcessingWorker {

    private final MediaMapper mediaMapper;
    private final MediaProcessingService mediaProcessingService;
    private final FileStorageService fileStorageService;
    private final AppProperties appProperties;
    private final SystemMonitorService systemMonitorService;

    private volatile boolean shuttingDown = false;

    @PostConstruct
    void initialize() {
        int cleaned = 0;
        try {
            cleaned = mediaProcessingService.cleanupTempDirectory();
        } catch (Exception ex) {
            log.warn("启动清理处理临时目录失败: {}", ex.toString());
        }
        if (!appProperties.media().processingEnabled()) {
            log.info("媒体处理 worker 未启用（MEDIA_PROCESSING_ENABLED=false）：上传直接 READY，不轮询；清理临时文件数={}",
                    cleaned);
            return;
        }
        try {
            int reset = mediaMapper.resetStuckProcessing();
            log.info("媒体处理 worker 启动：遗留 PROCESSING→PENDING 重置数={}，清理临时文件数={}，pollMs={}，"
                            + "图片并发=1 视频并发=1，总并发=2",
                    reset, cleaned, appProperties.media().processPollMs());
        } catch (Exception ex) {
            log.error("媒体处理 worker 启动恢复失败（请确认已执行 sql/03_phase4_media_processing.sql）: {}",
                    ex.toString());
        }
    }

    @PreDestroy
    void markShutdown() {
        shuttingDown = true;
    }

    // ------------------------------------------------------------------ 轮询入口（各自单并发）

    @Scheduled(initialDelayString = "${app.media.process-poll-ms:2000}",
            fixedDelayString = "${app.media.process-poll-ms:2000}")
    public void pollImages() {
        drain(MediaKind.IMAGE);
    }

    @Scheduled(initialDelayString = "${app.media.process-poll-ms:2000}",
            fixedDelayString = "${app.media.process-poll-ms:2000}")
    public void pollVideos() {
        drain(MediaKind.VIDEO);
    }

    /** 当前类型的 PENDING 队列逐个处理（同一方法串行 → 单类型单并发）；无任务即返回，等待下一次 fixedDelay。 */
    private void drain(MediaKind kind) {
        if (shuttingDown || !appProperties.media().processingEnabled()) {
            return;
        }
        while (!shuttingDown) {
            Long id;
            try {
                id = mediaMapper.selectNextPendingId(kind.name());
            } catch (Exception ex) {
                log.warn("查询待处理素材失败 type={}: {}", kind, ex.toString());
                return;
            }
            if (id == null) {
                return;
            }
            boolean claimed;
            try {
                claimed = mediaMapper.claimPending(id, TimeUtils.now()) == 1;
            } catch (Exception ex) {
                log.warn("认领待处理素材失败 mediaId={}: {}", id, ex.toString());
                return;
            }
            if (!claimed) {
                continue;
            }
            processOne(id, kind);
        }
    }

    // ------------------------------------------------------------------ 单条处理

    private void processOne(Long id, MediaKind kind) {
        long startedNanos = System.nanoTime();
        Media media;
        try {
            media = mediaMapper.selectById(id);
        } catch (Exception ex) {
            log.warn("读取待处理素材失败 mediaId={}: {}", id, ex.toString());
            return;
        }
        if (media == null) {
            log.info("素材在处理开始前已被删除，跳过 mediaId={}", id);
            return;
        }
        long sourceSize = media.getFileSize() == null ? 0L : media.getFileSize();
        Path sourcePath = fileStorageService.resolveExisting(media.getStorageKey());
        if (sourcePath == null) {
            log.warn("素材处理开始：原文件缺失 mediaId={} type={}", id, kind);
            markFailed(media, kind, startedNanos, sourceSize, "原始文件不存在或已被删除", "locate", null, null);
            return;
        }
        try {
            sourceSize = Files.size(sourcePath);
        } catch (IOException ignored) {
            // 用数据库记录的大小做日志
        }
        log.info("素材处理开始 mediaId={} type={} size={}", id, kind, sourceSize);

        MediaProcessingService.Outcome outcome;
        try {
            outcome = mediaProcessingService.process(media, sourcePath);
        } catch (MediaProcessException.ProcessingInterruptedException ex) {
            // 应用关闭/重启：不标记失败，保留 PROCESSING，启动恢复时重置 PENDING 重新处理
            log.info("素材处理被中断（应用关闭/重启），保留 PROCESSING 待启动恢复 mediaId={} type={}", id, kind);
            return;
        } catch (MediaProcessException ex) {
            markFailed(media, kind, startedNanos, sourceSize, ex.getUserMessage(), ex.getStage(),
                    ex.getStderrTail(), ex);
            return;
        } catch (Exception ex) {
            log.error("素材处理发生未预期异常 mediaId={} type={}", id, kind, ex);
            markFailed(media, kind, startedNanos, sourceSize, "素材处理失败，请稍后重试", "unexpected", null, ex);
            return;
        }

        Path producedFile = outcome.outputFile();
        try {
            // 写回前重新检查行存在与状态（删除/编辑并发安全）
            Media latest;
            try {
                latest = mediaMapper.selectById(id);
            } catch (Exception ex) {
                log.error("素材处理完成但读取最新行失败，保留 PROCESSING 待重启恢复 mediaId={}: {}", id, ex.toString());
                return;
            }
            if (latest == null) {
                log.info("素材处理期间已被删除，放弃写回并清理临时产物 mediaId={}", id);
                return;
            }
            if (latest.getProcessStatus() != ProcessStatus.PROCESSING) {
                log.warn("素材状态已变更（期望 PROCESSING，实际 {}），放弃写回并清理临时产物 mediaId={}",
                        latest.getProcessStatus(), id);
                return;
            }

            if (outcome.replacedFile()) {
                try {
                    replaceFile(producedFile, fileStorageService.resolve(latest.getStorageKey()));
                    producedFile = null;
                } catch (Exception ex) {
                    log.warn("替换素材文件失败 mediaId={}: {}", id, ex.toString());
                    markFailed(media, kind, startedNanos, sourceSize, "素材处理失败，请稍后重试", "replace",
                            null, ex);
                    return;
                }
            }

            LocalDateTime finishedAt = TimeUtils.now();
            int rows;
            try {
                rows = mediaMapper.update(null, new LambdaUpdateWrapper<Media>()
                        .eq(Media::getId, id)
                        .eq(Media::getProcessStatus, ProcessStatus.PROCESSING.name())
                        .set(Media::getProcessStatus, ProcessStatus.READY.name())
                        .set(Media::getFileSize, outcome.newFileSize())
                        .set(Media::getMimeType, outcome.mimeType())
                        .set(Media::getOriginalName, outcome.originalName())
                        .set(Media::getWidth, outcome.width())
                        .set(Media::getHeight, outcome.height())
                        .set(Media::getDurationMs, outcome.durationMs())
                        .set(Media::getProcessError, null)
                        .set(Media::getProcessedAt, finishedAt));
            } catch (Exception ex) {
                // 文件已替换但 DB 写回失败：保留 PROCESSING 待重启恢复（不删除文件）
                log.error("素材处理完成但写回数据库失败，保留 PROCESSING 待重启恢复 mediaId={} type={}: {}",
                        id, kind, ex.toString());
                return;
            }
            if (rows != 1) {
                log.warn("素材处理结果写回未命中（行被并发删除/状态变更），清理已写入文件 mediaId={}", id);
                if (outcome.replacedFile()) {
                    fileStorageService.deleteQuietly(media.getStorageKey());
                }
                return;
            }
            log.info("素材处理完成 mediaId={} type={} 耗时={}ms size={}->{} dims={}x{} status=READY",
                    id, kind, elapsedMs(startedNanos), sourceSize, outcome.newFileSize(),
                    outcome.width(), outcome.height());
        } finally {
            if (producedFile != null) {
                deleteTemp(producedFile);
            }
            // 成功替换/失败删文件/放弃写回都可能改变 uploads 统计 → 主动失效 30s 缓存
            systemMonitorService.invalidateUploadsUsageCache();
        }
    }

    // ------------------------------------------------------------------ 失败 / 文件替换

    /**
     * 失败：写 FAILED + 简短安全 process_error + processed_at，保留 DB 行；随后删除原文件释放磁盘。
     * 若行已被并发删除（update 返回 0）也尽力清理原文件；若 DB 写回异常则保留 PROCESSING 待重启重试（不删文件）。
     */
    private void markFailed(Media media, MediaKind kind, long startedNanos, long sourceSize,
                            String userMessage, String stage, String stderrTail, Throwable ex) {
        String safeMessage = TextUtils.truncate(
                userMessage == null || userMessage.isBlank() ? "素材处理失败，请稍后重试" : userMessage, 255);
        long costMs = elapsedMs(startedNanos);
        log.warn("素材处理失败 mediaId={} type={} stage={} 耗时={}ms size={} error={} detail={} stderrTail={}",
                media.getId(), kind, stage, costMs, sourceSize, safeMessage,
                ex == null ? null : String.valueOf(ex.getMessage()),
                stderrTail == null || stderrTail.isBlank() ? "(empty)" : TextUtils.truncate(stderrTail, 2000));

        boolean mayDeleteOriginal = false;
        try {
            int rows = mediaMapper.update(null, new LambdaUpdateWrapper<Media>()
                    .eq(Media::getId, media.getId())
                    .eq(Media::getProcessStatus, ProcessStatus.PROCESSING.name())
                    .set(Media::getProcessStatus, ProcessStatus.FAILED.name())
                    .set(Media::getProcessError, safeMessage)
                    .set(Media::getProcessedAt, TimeUtils.now())
                    .set(Media::getWidth, null)
                    .set(Media::getHeight, null)
                    .set(Media::getDurationMs, null));
            mayDeleteOriginal = true;
            if (rows != 1) {
                log.info("素材失败状态写回未命中（行已被删除或状态变更），仍尝试清理原文件 mediaId={}",
                        media.getId());
            }
        } catch (Exception dbEx) {
            log.error("素材失败状态写回异常，保留 PROCESSING 待重启恢复 mediaId={}: {}",
                    media.getId(), dbEx.toString());
        }
        if (mayDeleteOriginal) {
            // 失败删除原文件，释放磁盘；保留 DB 行供 owner/admin 查看与删除
            fileStorageService.deleteQuietly(media.getStorageKey());
            log.info("素材处理失败：已删除原文件释放磁盘 mediaId={} type={}", media.getId(), kind);
        }
    }

    private void replaceFile(Path source, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException atomicFailure) {
            // Windows 上目标已存在/杀毒占用时原子替换可能失败：回退普通替换
            try {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException fallbackFailure) {
                fallbackFailure.addSuppressed(atomicFailure);
                throw fallbackFailure;
            }
        }
    }

    private void deleteTemp(Path temp) {
        try {
            Files.deleteIfExists(temp);
        } catch (IOException ex) {
            log.warn("清理处理临时产物失败 path={}: {}", temp.getFileName(), ex.toString());
        }
    }

    private long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }
}
