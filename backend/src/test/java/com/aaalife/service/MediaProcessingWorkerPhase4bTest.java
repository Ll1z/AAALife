package com.aaalife.service;

import com.aaalife.config.AppProperties;
import com.aaalife.domain.Media;
import com.aaalife.domain.MediaKind;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.mapper.MediaMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第 4b 期 worker 落位/写回/清理单测（mock mapper / storage / processing service，不连 DB/ffmpeg）：
 * - 成功：main→storage、playback→派生 key、cover→派生 key，一次 UPDATE 写 READY + 新列；
 * - 失败（仅 main 失败）：UPDATE 写 FAILED，并按去重集合删除 storage + 派生 playback + 派生 cover（含遗留候选）。
 */
class MediaProcessingWorkerPhase4bTest {

    @TempDir
    Path tempDir;

    /** 纯单测无 Spring/MyBatis 上下文：先初始化 Media 的 TableInfo，LambdaUpdateWrapper 的方法引用列解析才可用。 */
    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), Media.class);
    }

    private static Media media() {
        Media media = new Media();
        media.setId(201L);
        media.setUserId(5L);
        media.setMediaType(MediaKind.VIDEO);
        media.setOriginalName("clip.mov");
        media.setStorageKey("5/uuid.mov");
        media.setMimeType("video/quicktime");
        media.setFileSize(100L);
        media.setOriginalSize(100L);
        media.setProcessStatus(ProcessStatus.PROCESSING);
        return media;
    }

    private AppProperties props() {
        AppProperties props = mock(AppProperties.class);
        when(props.media()).thenReturn(MediaProcessingServicePhase4bTest.mediaConfig(tempDir));
        return props;
    }

    private MediaMapper pendingMapper(Media media) {
        MediaMapper mapper = mock(MediaMapper.class);
        when(mapper.selectNextPendingId("VIDEO")).thenReturn(201L, (Long) null);
        when(mapper.claimPending(eq(201L), any())).thenReturn(1);
        when(mapper.selectById(201L)).thenReturn(media);
        when(mapper.update(isNull(), any(LambdaUpdateWrapper.class))).thenReturn(1);
        return mapper;
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void success_movesMainPlaybackCover_andWritesReadyWithAllFields() throws Exception {
        Path source = tempDir.resolve("src.mov");
        Files.writeString(source, "SOURCE");
        Media media = media();
        MediaMapper mapper = pendingMapper(media);
        FileStorageService storage = mock(FileStorageService.class);
        Path mainTarget = tempDir.resolve("uploads/5/uuid.mov");
        Path playbackTarget = tempDir.resolve("uploads/5/uuid-playback.mp4");
        Path coverTarget = tempDir.resolve("uploads/5/uuid-cover.jpg");
        when(storage.resolveExisting("5/uuid.mov")).thenReturn(source);
        when(storage.resolve("5/uuid.mov")).thenReturn(mainTarget);
        when(storage.resolve("5/uuid-playback.mp4")).thenReturn(playbackTarget);
        when(storage.resolve("5/uuid-cover.jpg")).thenReturn(coverTarget);
        Path processing = tempDir.resolve("processing");
        Files.createDirectories(processing);
        Path mainTemp = Files.writeString(processing.resolve("banmu-media-video-201-main.mp4"), "MAIN-MP4");
        Path playbackTemp = Files.writeString(processing.resolve("banmu-media-playback-201-pb.mp4"), "PLAYBACK");
        Path coverTemp = Files.writeString(processing.resolve("banmu-media-cover-201.jpg"), "COVER");
        MediaProcessingService svc = mock(MediaProcessingService.class);
        when(svc.process(any(), any())).thenReturn(new MediaProcessingService.Outcome(
                mainTemp, true, 8L, "video/mp4", "clip.mp4", 1920, 1080, 6000L,
                new MediaProcessingService.PlaybackOutcome(playbackTemp, false, 8L, 1280, 720),
                new MediaProcessingService.CoverOutcome(coverTemp, 5L, "image/jpeg", 640, 360)));
        SystemMonitorService monitor = mock(SystemMonitorService.class);
        MediaProcessingWorker worker = new MediaProcessingWorker(mapper, svc, storage, props(), monitor);

        worker.pollVideos();

        // 三个产物文件均落到 uploads（派生 key 与 storageKey 同目录同基名）
        assertEquals("MAIN-MP4", Files.readString(mainTarget));
        assertEquals("PLAYBACK", Files.readString(playbackTarget));
        assertEquals("COVER", Files.readString(coverTarget));
        assertFalse(Files.exists(mainTemp));
        assertFalse(Files.exists(playbackTemp));
        assertFalse(Files.exists(coverTemp));
        ArgumentCaptor<LambdaUpdateWrapper> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        for (String col : new String[]{"process_status", "file_size", "mime_type", "original_name", "width",
                "height", "duration_ms", "playback_key", "playback_size", "playback_width", "playback_height",
                "cover_key", "cover_size", "cover_mime", "cover_width", "cover_height", "process_error",
                "processed_at"}) {
            assertTrue(sqlSet.contains(col), "UPDATE 缺少列 " + col + " in " + sqlSet);
        }
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains("5/uuid-playback.mp4"));
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains("5/uuid-cover.jpg"));
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains("READY"));
        verify(storage, never()).deleteQuietly(anyString());
        verify(monitor).invalidateUploadsUsageCache();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void mainFailure_marksFailed_andDeletesStoragePlusDerivedPlaybackAndCover() throws Exception {
        Path source = tempDir.resolve("broken.mov");
        Files.writeString(source, "BROKEN");
        Media media = media();
        MediaMapper mapper = pendingMapper(media);
        FileStorageService storage = mock(FileStorageService.class);
        when(storage.resolveExisting("5/uuid.mov")).thenReturn(source);
        MediaProcessingService svc = mock(MediaProcessingService.class);
        when(svc.process(any(), any())).thenThrow(new MediaProcessException(
                "视频转码失败，请稍后重试", "ffmpeg", "boom", "moov atom not found"));
        SystemMonitorService monitor = mock(SystemMonitorService.class);
        MediaProcessingWorker worker = new MediaProcessingWorker(mapper, svc, storage, props(), monitor);

        worker.pollVideos();

        ArgumentCaptor<LambdaUpdateWrapper> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet.contains("process_status") && sqlSet.contains("process_error")
                && sqlSet.contains("playback_key") && sqlSet.contains("cover_key"), sqlSet);
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains("FAILED"));
        assertTrue(captor.getValue().getParamNameValuePairs().values().contains("视频转码失败，请稍后重试"));
        // 去重清理：storage + 派生 playback + 派生 cover（DB 中尚未记录，但需要清中断遗留候选）
        verify(storage, times(1)).deleteQuietly("5/uuid.mov");
        verify(storage, times(1)).deleteQuietly("5/uuid-playback.mp4");
        verify(storage, times(1)).deleteQuietly("5/uuid-cover.jpg");
        verify(monitor, times(1)).invalidateUploadsUsageCache();
    }
}
