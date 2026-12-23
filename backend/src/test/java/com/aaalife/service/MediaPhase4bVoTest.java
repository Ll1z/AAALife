package com.aaalife.service;

import com.aaalife.domain.Media;
import com.aaalife.domain.MediaKind;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.domain.Visibility;
import com.aaalife.dto.admin.AdminMediaVO;
import com.aaalife.dto.media.MediaOwnerVO;
import com.aaalife.dto.media.MediaVO;
import com.aaalife.mapper.AdminQueryMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 第 4b 期逻辑单测：MediaVO / AdminMediaVO 末尾 playbackSize / coverUrl、stream/download URL 语义、旧行 null 兼容。
 */
class MediaPhase4bVoTest {

    private static Media media() {
        Media media = new Media();
        media.setId(7L);
        media.setUserId(5L);
        media.setTitle("视频");
        media.setDescription("");
        media.setMediaType(MediaKind.VIDEO);
        media.setOriginalName("clip.mp4");
        media.setMimeType("video/mp4");
        media.setFileSize(1000L);
        media.setVisibility(Visibility.PUBLIC);
        media.setProcessStatus(ProcessStatus.READY);
        media.setStorageKey("5/uuid.mp4");
        return media;
    }

    private static MediaVO toVo(Media media) {
        return new UserAssembler().toMediaVO(media, (MediaOwnerVO) null);
    }

    @Test
    void mediaVo_readyVideoWithPlaybackAndCover_appendsFieldsAndKeepsUrls() {
        Media media = media();
        media.setPlaybackKey("5/uuid-playback.mp4");
        media.setPlaybackSize(600L);
        media.setPlaybackWidth(1280);
        media.setPlaybackHeight(720);
        media.setCoverKey("5/uuid-cover.jpg");
        media.setCoverSize(1234L);
        media.setCoverMime("image/jpeg");
        media.setCoverWidth(640);
        media.setCoverHeight(360);

        MediaVO vo = toVo(media);
        assertEquals(600L, vo.playbackSize());
        assertEquals("/api/media/7/cover", vo.coverUrl());
        // streamUrl 仍是默认播放流的相对路径；downloadUrl 仍是主文件（实际切换在后端 openPlaybackContent/openContent）
        assertEquals("/api/media/7/stream", vo.streamUrl());
        assertEquals("/api/media/7/download", vo.downloadUrl());
        assertEquals(1000L, vo.fileSize());
    }

    @Test
    void mediaVo_reusedPlayback_keyEqualsStorage_playbackSizeEqualsFileSize() {
        Media media = media();
        media.setPlaybackKey(media.getStorageKey());
        media.setPlaybackSize(1000L);
        MediaVO vo = toVo(media);
        assertEquals(1000L, vo.playbackSize());
        assertNull(vo.coverUrl());
    }

    @Test
    void mediaVo_oldRows_noPlaybackNoCover_bothNull() {
        Media media = media();
        media.setProcessStatus(ProcessStatus.READY);
        MediaVO vo = toVo(media);
        assertNull(vo.playbackSize());
        assertNull(vo.coverUrl());
        assertNull(vo.playbackSize(), "旧视频无 playback 时为 null（不能回退成 fileSize）");
    }

    @Test
    void mediaVo_image_noPlayback_coverUrlWhenReady() {
        Media media = media();
        media.setMediaType(MediaKind.IMAGE);
        media.setMimeType("image/jpeg");
        media.setOriginalName("photo.jpg");
        media.setCoverKey("5/uuid-cover.jpg");
        media.setPlaybackKey(null);
        MediaVO vo = toVo(media);
        assertNull(vo.playbackSize());
        assertEquals("/api/media/7/cover", vo.coverUrl());
    }

    @Test
    void mediaVo_nonReady_hidesCoverUrlEvenIfCoverKeyPresent() {
        Media media = media();
        media.setCoverKey("5/uuid-cover.jpg");
        for (ProcessStatus status : new ProcessStatus[]{ProcessStatus.PENDING, ProcessStatus.PROCESSING,
                ProcessStatus.FAILED}) {
            media.setProcessStatus(status);
            assertNull(toVo(media).coverUrl(), "非 READY 不暴露 coverUrl: " + status);
        }
        media.setProcessStatus(ProcessStatus.READY);
        media.setCoverKey("   ");
        assertNull(toVo(media).coverUrl(), "空白 coverKey 不暴露");
    }

    @Test
    void adminMediaVo_ready_coverUrlIsAdminPath_andPlaybackSize() {
        AdminQueryMapper.MediaRow row = adminRow();
        row.setProcessStatus(ProcessStatus.READY);
        row.setPlaybackKey("5/uuid-playback.mp4");
        row.setPlaybackSize(600L);
        row.setCoverKey("5/uuid-cover.jpg");
        row.setCoverSize(1234L);
        row.setProcessError(null);
        AdminService adminService = new AdminService(null, new UserAssembler());
        AdminMediaVO vo = adminService.toAdminMediaVO(row);
        assertEquals(600L, vo.playbackSize());
        assertEquals("/api/admin/media/99/cover", vo.coverUrl());
        assertEquals("/api/admin/media/99/stream", vo.streamUrl());
        assertEquals("/api/admin/media/99/download", vo.downloadUrl());
        assertEquals(1000L, vo.fileSize());
        assertNull(vo.processError());
    }

    @Test
    void adminMediaVo_reuse_playbackSizeFallbackAndNullForOldRows() {
        AdminQueryMapper.MediaRow row = adminRow();
        row.setProcessStatus(ProcessStatus.READY);
        row.setPlaybackKey("5/uuid.mp4");
        row.setPlaybackSize(null);
        AdminService adminService = new AdminService(null, new UserAssembler());
        AdminMediaVO reuse = adminService.toAdminMediaVO(row);
        assertEquals(1000L, reuse.playbackSize(), "复用 main 且 playback_size 空时回退 fileSize");

        AdminQueryMapper.MediaRow oldRow = adminRow();
        oldRow.setProcessStatus(ProcessStatus.READY);
        oldRow.setPlaybackKey(null);
        oldRow.setCoverKey(null);
        AdminMediaVO old = adminService.toAdminMediaVO(oldRow);
        assertNull(old.playbackSize());
        assertNull(old.coverUrl());
    }

    @Test
    void adminMediaVo_nonReady_hidesCoverUrl() {
        AdminQueryMapper.MediaRow row = adminRow();
        row.setProcessStatus(ProcessStatus.FAILED);
        row.setCoverKey("5/uuid-cover.jpg");
        row.setProcessError("视频转码失败，请稍后重试");
        AdminMediaVO vo = new AdminService(null, new UserAssembler()).toAdminMediaVO(row);
        assertNull(vo.coverUrl());
        assertEquals("视频转码失败，请稍后重试", vo.processError());
    }

    private static AdminQueryMapper.MediaRow adminRow() {
        AdminQueryMapper.MediaRow row = new AdminQueryMapper.MediaRow();
        row.setId(99L);
        row.setOwnerId(5L);
        row.setOwnerUsername("alice");
        row.setOwnerNickname("小半");
        row.setOwnerEmail("alice@example.test");
        row.setTitle("视频");
        row.setDescription("");
        row.setMediaType(MediaKind.VIDEO);
        row.setOriginalName("clip.mp4");
        row.setMimeType("video/mp4");
        row.setFileSize(1000L);
        row.setVisibility(Visibility.PUBLIC);
        return row;
    }
}
