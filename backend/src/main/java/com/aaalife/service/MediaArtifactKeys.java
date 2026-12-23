package com.aaalife.service;

import com.aaalife.domain.Media;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 第 4b 期：媒体产物 storage key 规则（纯函数，便于单测）。
 *
 * <p>main 仍是 storage_key；播放版与封面是同一目录下由 storage_key 派生的独立文件（UUID 基名不变）：
 * {userId}/{uuid}.mov → {userId}/{uuid}-playback.mp4、{userId}/{uuid}-cover.jpg。
 * 复用 main 时 playback_key = storage_key（不产生额外文件）。</p>
 */
public final class MediaArtifactKeys {

    public static final String PLAYBACK_SUFFIX = "-playback.mp4";
    public static final String COVER_SUFFIX = "-cover.jpg";

    private MediaArtifactKeys() {
    }

    private static String derive(String storageKey, String suffix) {
        if (storageKey == null || storageKey.isBlank()) {
            return null;
        }
        int slash = Math.max(storageKey.lastIndexOf('/'), storageKey.lastIndexOf('\\'));
        int dot = storageKey.lastIndexOf('.');
        String base = dot > slash ? storageKey.substring(0, dot) : storageKey;
        return base + suffix;
    }

    /** 默认播放版（720p 独立文件）的相对 storage key；与复用 main 无关。 */
    public static String playbackKeyFor(String storageKey) {
        return derive(storageKey, PLAYBACK_SUFFIX);
    }

    /** 封面 JPG 的相对 storage key（独立文件）。 */
    public static String coverKeyFor(String storageKey) {
        return derive(storageKey, COVER_SUFFIX);
    }

    /**
     * 删除/失败清理时要尝试删除的全部 key（有序去重）：storage + 数据库记录的 playback（仅当不同于 storage）
     * + 数据库记录的 cover + 由 storageKey 派生的 playback/cover 固定候选（用于清理「文件已落位但 DB 尚未写回」
     * 的中断遗留；不存在时 deleteQuietly 为空操作）。旧素材（无产物）多出的派生 key 也不存在，不影响旧行为。
     */
    public static Set<String> cleanupKeys(Media media) {
        Set<String> keys = new LinkedHashSet<>();
        if (media == null) {
            return keys;
        }
        String storageKey = media.getStorageKey();
        if (storageKey != null && !storageKey.isBlank()) {
            keys.add(storageKey);
        }
        String playbackKey = media.getPlaybackKey();
        if (playbackKey != null && !playbackKey.isBlank() && !playbackKey.equals(storageKey)) {
            keys.add(playbackKey);
        }
        String coverKey = media.getCoverKey();
        if (coverKey != null && !coverKey.isBlank()) {
            keys.add(coverKey);
        }
        String derivedPlayback = playbackKeyFor(storageKey);
        if (derivedPlayback != null && !derivedPlayback.equals(storageKey)) {
            keys.add(derivedPlayback);
        }
        String derivedCover = coverKeyFor(storageKey);
        if (derivedCover != null) {
            keys.add(derivedCover);
        }
        return keys;
    }
}
