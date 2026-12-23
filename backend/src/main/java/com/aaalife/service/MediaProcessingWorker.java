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
 * 第 4 期 + 4b 媒体处理 worker（单机、进程内、轮询式）：
 * - 图片与视频各一个 @Scheduled 轮询方法（fixedDelay 串行）→ 单类型单并发、总并发 2；
 *   调度线程池大小 4（SchedulingConfig），长视频不会阻塞图片与告警检查；
 * - 启动：清理处理临时目录遗留文件；把上次进程遗留的 PROCESSING 重置为 PENDING；开关关闭时不轮询；
 * - 每次用原子 UPDATE ... WHERE process_status='PENDING' 认领；处理完成后先校验行存在/仍 PROCESSING，
 *   再落位 main（可保留原图不替换）、playback（若为独立文件）与 cover，最后一次性条件更新为 READY
 *   （main + playback尝试 + cover尝试均完成后才 READY）；playback/cover 落位失败只 WARN 降级，不影响 READY；
 * - 失败只发生在 main：写 FAILED + 安全文案 + processed_at，并删除原文件及 playback/cover（含中断遗留的派生 key）；
 * - 删除/写回未命中时清理已写入的 main/playback/cover（去重）；删除后 worker 安全退出并清理临时文件；
 * - 关闭中断时强杀 ffmpeg/convert 并保留 PROCESSING，下次启动恢复 PENDING 重新处理。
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
                            + "图片并发=1 视频并发=1，总并发=2；playback/cover=第4b期",
                    reset, cleaned, appProperties.media().processPollMs());
        } catch (Exception ex) {
            log.error("媒体处理 worker 启动恢复失败（请确认已执行 sql/03 + sql/04 迁移）: {}",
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

        // 第 4b 期：一次处理可能产出 main / playback / cover 三个临时文件；分别负责落位与失败清理
        Path producedMain = outcome.outputFile();
        MediaProcessingService.PlaybackOutcome playback = outcome.playback();
        Path producedPlayback = playback != null && !playback.reuseMain() ? playback.outputFile() : null;
        MediaProcessingService.CoverOutcome cover = outcome.cover();
        Path producedCover = cover != null ? cover.outputFile() : null;
        boolean mainMoved = false;
        String movedPlaybackKey = null;
        String movedCoverKey = null;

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

            String storageKey = latest.getStorageKey();
            String derivedPlaybackKey = MediaArtifactKeys.playbackKeyFor(storageKey);
            String derivedCoverKey = MediaArtifactKeys.coverKeyFor(storageKey);

            // 1) main：替换 storage_key（保留原图时 replacedFile=false，不替换）
            if (outcome.replacedFile()) {
                try {
                    replaceFile(producedMain, fileStorageService.resolve(storageKey));
                    mainMoved = true;
                    producedMain = null;
                } catch (Exception ex) {
                    log.warn("替换素材 main 文件失败 mediaId={}: {}", id, ex.toString());
                    markFailed(media, kind, startedNanos, sourceSize, "素材处理失败，请稍后重试", "replace",
                            null, ex);
                    return;
                }
            }

            // 2) playback：复用 main（无文件）或独立文件；落位失败 best-effort 降级为无播放版（stream 回退 main）
            String effectivePlaybackKey = null;
            Long effectivePlaybackSize = null;
            Integer effectivePlaybackWidth = null;
            Integer effectivePlaybackHeight = null;
            if (playback != null) {
                if (playback.reuseMain()) {
                    effectivePlaybackKey = storageKey;
                    effectivePlaybackSize = playback.size();
                    effectivePlaybackWidth = playback.width();
                    effectivePlaybackHeight = playback.height();
                } else if (producedPlayback != null && derivedPlaybackKey != null) {
                    try {
                        replaceFile(producedPlayback, fileStorageService.resolve(derivedPlaybackKey));
                        movedPlaybackKey = derivedPlaybackKey;
                        producedPlayback = null;
                        effectivePlaybackKey = derivedPlaybackKey;
                        effectivePlaybackSize = playback.size();
                        effectivePlaybackWidth = playback.width();
                        effectivePlaybackHeight = playback.height();
                    } catch (Exception ex) {
                        log.warn("播放版落位失败，降级为无播放版（stream 回退 main） mediaId={}: {}", id, ex.toString());
                        fileStorageService.deleteQuietly(derivedPlaybackKey);
                    }
                }
            }

            // 3) cover：独立文件；落位失败 best-effort 降级为无封面（coverUrl=null）
            String effectiveCoverKey = null;
            Long effectiveCoverSize = null;
            String effectiveCoverMime = null;
            Integer effectiveCoverWidth = null;
            Integer effectiveCoverHeight = null;
            if (cover != null && producedCover != null && derivedCoverKey != null) {
                try {
                    replaceFile(producedCover, fileStorageService.resolve(derivedCoverKey));
                    movedCoverKey = derivedCoverKey;
                    producedCover = null;
                    effectiveCoverKey = derivedCoverKey;
                    effectiveCoverSize = cover.size();
                    effectiveCoverMime = cover.mimeType();
                    effectiveCoverWidth = cover.width();
                    effectiveCoverHeight = cover.height();
                } catch (Exception ex) {
                    log.warn("封面落位失败，降级为无封面 mediaId={}: {}", id, ex.toString());
                    fileStorageService.deleteQuietly(derivedCoverKey);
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
                        .set(Media::getPlaybackKey, effectivePlaybackKey)
                        .set(Media::getPlaybackSize, effectivePlaybackSize)
                        .set(Media::getPlaybackWidth, effectivePlaybackWidth)
                        .set(Media::getPlaybackHeight, effectivePlaybackHeight)
                        .set(Media::getCoverKey, effectiveCoverKey)
                        .set(Media::getCoverSize, effectiveCoverSize)
                        .set(Media::getCoverMime, effectiveCoverMime)
                        .set(Media::getCoverWidth, effectiveCoverWidth)
                        .set(Media::getCoverHeight, effectiveCoverHeight)
                        .set(Media::getProcessError, null)
                        .set(Media::getProcessedAt, finishedAt));
            } catch (Exception ex) {
                // 文件已落位但 DB 写回失败：保留 PROCESSING 待重启恢复（不删除文件；重启重试会覆盖派生 key）
                log.error("素材处理完成但写回数据库失败，保留 PROCESSING 待重启恢复 mediaId={} type={}: {}",
                        id, kind, ex.toString());
                return;
            }
            if (rows != 1) {
                log.warn("素材处理结果写回未命中（行被并发删除/状态变更），清理已写入文件 mediaId={}", id);
                if (mainMoved) {
                    fileStorageService.deleteQuietly(storageKey);
                }
                if (movedPlaybackKey != null) {
                    fileStorageService.deleteQuietly(movedPlaybackKey);
                }
                if (movedCoverKey != null) {
                    fileStorageService.deleteQuietly(movedCoverKey);
                }
                return;
            }
            log.info("素材处理完成 mediaId={} type={} 耗时={}ms size={}->{} dims={}x{} playback={}({}) cover={}({}) "
                            + "status=READY",
                    id, kind, elapsedMs(startedNanos), sourceSize, outcome.newFileSize(),
                    outcome.width(), outcome.height(),
                    effectivePlaybackKey == null ? "none"
                            : (playback != null && playback.reuseMain() ? "reuse-main" : "encoded"),
                    effectivePlaybackSize == null ? "-" : effectivePlaybackSize,
                    effectiveCoverKey == null ? "none" : "jpeg",
                    effectiveCoverSize == null ? "-" : effectiveCoverSize);
        } finally {
            // 未落位的临时产物（main/playback/cover）统一清理；已落位的已在上面置 null
            deleteTemp(producedMain);
            deleteTemp(producedPlayback);
            deleteTemp(producedCover);
            // 成功替换/失败删文件/放弃写回都可能改变 uploads 统计 → 主动失效 30s 缓存
            systemMonitorService.invalidateUploadsUsageCache();
        }
    }

    // ------------------------------------------------------------------ 失败 / 文件替换

    /**
     * 失败（仅 main 失败）：写 FAILED + 简短安全 process_error + processed_at，保留 DB 行；随后删除原文件、
     * playback（若不同于 main）与 cover（含中断遗留的派生 key，去重）。若行已被并发删除（update 返回 0）
     * 也尽力清理；若 DB 写回异常则保留 PROCESSING 待重启重试（不删文件）。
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

        boolean mayDeleteArtifacts = false;
        try {
            int rows = mediaMapper.update(null, new LambdaUpdateWrapper<Media>()
                    .eq(Media::getId, media.getId())
                    .eq(Media::getProcessStatus, ProcessStatus.PROCESSING.name())
                    .set(Media::getProcessStatus, ProcessStatus.FAILED.name())
                    .set(Media::getProcessError, safeMessage)
                    .set(Media::getProcessedAt, TimeUtils.now())
                    .set(Media::getWidth, null)
                    .set(Media::getHeight, null)
                    .set(Media::getDurationMs, null)
                    .set(Media::getPlaybackKey, null)
                    .set(Media::getPlaybackSize, null)
                    .set(Media::getPlaybackWidth, null)
                    .set(Media::getPlaybackHeight, null)
                    .set(Media::getCoverKey, null)
                    .set(Media::getCoverSize, null)
                    .set(Media::getCoverMime, null)
                    .set(Media::getCoverWidth, null)
                    .set(Media::getCoverHeight, null));
            mayDeleteArtifacts = true;
            if (rows != 1) {
                log.info("素材失败状态写回未命中（行已被删除或状态变更），仍尝试清理产物 mediaId={}",
                        media.getId());
            }
        } catch (Exception dbEx) {
            log.error("素材失败状态写回异常，保留 PROCESSING 待重启恢复 mediaId={}: {}",
                    media.getId(), dbEx.toString());
        }
        if (mayDeleteArtifacts) {
            // 失败删除 main + playback（不同于 main 时）+ cover（含派生的中断遗留 key），去重后逐个尽力删除
            for (String key : MediaArtifactKeys.cleanupKeys(media)) {
                fileStorageService.deleteQuietly(key);
            }
            systemMonitorService.invalidateUploadsUsageCache();
            log.info("素材处理失败：已清理 main/playback/cover 产物释放磁盘 mediaId={} type={}", media.getId(), kind);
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
        if (temp == null) {
            return;
        }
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
