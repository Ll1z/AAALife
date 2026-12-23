package com.aaalife.service;

import com.aaalife.domain.Media;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4b 期逻辑单测：playback/cover 派生 key、删除/失败清理集合去重（复用 main 时不重复计/删）。
 */
class MediaArtifactKeysTest {

    @Test
    void derivedKeys_keepSameDirectoryAndBasename() {
        assertEquals("12/abc-playback.mp4", MediaArtifactKeys.playbackKeyFor("12/abc.mov"));
        assertEquals("12/abc-cover.jpg", MediaArtifactKeys.coverKeyFor("12/abc.mov"));
        assertEquals("12/abc-playback.mp4", MediaArtifactKeys.playbackKeyFor("12/abc.jpg"));
        assertEquals("12/abc-cover.jpg", MediaArtifactKeys.coverKeyFor("12/abc.webp"));
        assertEquals("12/abc.def-playback.mp4", MediaArtifactKeys.playbackKeyFor("12/abc.def.png"));
        assertNull(MediaArtifactKeys.playbackKeyFor(null));
        assertNull(MediaArtifactKeys.coverKeyFor("  "));
    }

    @Test
    void cleanupKeys_uniqueSeparatePlaybackAndCover() {
        Media media = new Media();
        media.setStorageKey("12/abc.mov");
        media.setPlaybackKey("12/abc-playback.mp4");
        media.setCoverKey("12/abc-cover.jpg");
        Set<String> keys = MediaArtifactKeys.cleanupKeys(media);
        assertEquals(List.of("12/abc.mov", "12/abc-playback.mp4", "12/abc-cover.jpg"), List.copyOf(keys));
        assertEquals(3, keys.size(), "storage/playback/cover 各删一次");
    }

    @Test
    void cleanupKeys_reusedPlaybackEqualsStorage_notDeletedTwiceOrCountedAsExtra() {
        Media media = new Media();
        media.setStorageKey("12/abc.mp4");
        media.setPlaybackKey("12/abc.mp4");
        media.setCoverKey("12/abc-cover.jpg");
        Set<String> keys = MediaArtifactKeys.cleanupKeys(media);
        assertEquals(List.of("12/abc.mp4", "12/abc-cover.jpg", "12/abc-playback.mp4"), List.copyOf(keys));
        assertEquals(1, keys.stream().filter("12/abc.mp4"::equals).count(), "复用 main 只删一次");
    }

    @Test
    void cleanupKeys_oldRowWithoutPlaybackCover_onlyStorageAndMissingDerivedCandidates() {
        Media old = new Media();
        old.setStorageKey("12/old.webm");
        Set<String> keys = MediaArtifactKeys.cleanupKeys(old);
        assertTrue(keys.contains("12/old.webm"));
        assertFalse(keys.contains("12/old.webm-playback.mp4"));
        // 派生候选用于清理「文件已落位但 DB 未写回」的中断遗留；对旧行不存在时 deleteQuietly 为空操作
        assertTrue(keys.contains("12/old-playback.mp4"));
        assertTrue(keys.contains("12/old-cover.jpg"));
        assertEquals(3, keys.size());
    }

    @Test
    void cleanupKeys_nullMedia_safeEmpty() {
        assertTrue(MediaArtifactKeys.cleanupKeys(null).isEmpty());
    }
}
