package com.aaalife.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 期逻辑单测：ffmpeg / ImageMagick 命令参数构建与尺寸/fps 计算（无需本机安装 ffmpeg/ImageMagick）。
 */
class MediaCommandBuilderTest {

    private static final Path SRC = Path.of("in.bin").toAbsolutePath();
    private static final Path OUT = Path.of("out.bin").toAbsolutePath();

    private static String valueAfter(List<String> cmd, String flag) {
        int index = cmd.indexOf(flag);
        assertTrue(index >= 0 && index + 1 < cmd.size(), "缺少参数 " + flag + " in " + cmd);
        return cmd.get(index + 1);
    }

    private static boolean hasPair(List<String> cmd, String a, String b) {
        for (int i = 0; i + 1 < cmd.size(); i++) {
            if (cmd.get(i).equals(a) && cmd.get(i + 1).equals(b)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 图片

    @Test
    void jpegCommand_autoOrient_resizeNoUpscale_strip_quality86() {
        List<String> cmd = MediaCommandBuilder.imageConvertCommand("convert", SRC, OUT, "jpg", 1920, 86, 84);
        assertEquals("convert", cmd.get(0));
        assertEquals(SRC.toString(), cmd.get(1));
        assertTrue(cmd.contains("-auto-orient"));
        assertEquals("1920x1920>", valueAfter(cmd, "-resize"), "长边 1920 且 > 只缩不放");
        assertTrue(cmd.contains("-strip"));
        assertEquals("86", valueAfter(cmd, "-quality"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
        assertFalse(cmd.contains("-layers"));
        assertFalse(cmd.contains("png:compression-level=9"));
    }

    @Test
    void webpCommand_keepsFormat_quality84() {
        List<String> cmd = MediaCommandBuilder.imageConvertCommand("convert", SRC, OUT, "webp", 1920, 86, 84);
        assertEquals("84", valueAfter(cmd, "-quality"));
        assertTrue(cmd.contains("-strip"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
    }

    @Test
    void pngCommand_usesHighestCompression() {
        List<String> cmd = MediaCommandBuilder.imageConvertCommand("convert", SRC, OUT, "png", 1920, 86, 84);
        assertTrue(hasPair(cmd, "-define", "png:compression-level=9"));
        assertFalse(cmd.contains("-quality"));
        assertTrue(cmd.contains("-strip"));
    }

    @Test
    void gifCommand_optimizesLayers() {
        List<String> cmd = MediaCommandBuilder.imageConvertCommand("convert", SRC, OUT, "gif", 1920, 86, 84);
        assertTrue(hasPair(cmd, "-layers", "Optimize"));
        assertTrue(cmd.contains("-coalesce"));
        assertTrue(cmd.contains("-strip"));
    }

    @Test
    void identifyCommand_usesPingAndFirstFrameFormat() {
        List<String> cmd = MediaCommandBuilder.imageIdentifyCommand("identify", SRC);
        assertEquals("identify", cmd.get(0));
        assertTrue(cmd.contains("-ping"));
        assertEquals("%w %h\n", valueAfter(cmd, "-format"));
        assertEquals(SRC.toString(), cmd.get(cmd.size() - 1));
    }

    // ------------------------------------------------------------------ 视频尺寸

    @Test
    void target_landscape_4kTo1080p() {
        MediaCommandBuilder.VideoTarget target = MediaCommandBuilder.targetForVideo(3840, 2160, 1920, 1080);
        assertEquals(1920, target.width());
        assertEquals(1080, target.height());
        assertTrue(target.scaled());
    }

    @Test
    void target_portrait_4kTo1080x1920() {
        MediaCommandBuilder.VideoTarget target = MediaCommandBuilder.targetForVideo(2160, 3840, 1920, 1080);
        assertEquals(1080, target.width());
        assertEquals(1920, target.height());
        assertTrue(target.scaled());
    }

    @Test
    void target_smallerThanLimit_neverUpscale() {
        MediaCommandBuilder.VideoTarget t1 = MediaCommandBuilder.targetForVideo(1280, 720, 1920, 1080);
        assertEquals(1280, t1.width());
        assertEquals(720, t1.height());
        assertFalse(t1.scaled());
        MediaCommandBuilder.VideoTarget t2 = MediaCommandBuilder.targetForVideo(640, 360, 1920, 1080);
        assertEquals(640, t2.width());
        assertEquals(360, t2.height());
        assertFalse(t2.scaled());
        MediaCommandBuilder.VideoTarget t3 = MediaCommandBuilder.targetForVideo(1080, 1920, 1920, 1080);
        assertEquals(1080, t3.width());
        assertEquals(1920, t3.height());
        assertFalse(t3.scaled());
    }

    @Test
    void target_ultrawideAndSquareAnd4to3() {
        MediaCommandBuilder.VideoTarget ultra = MediaCommandBuilder.targetForVideo(2560, 1080, 1920, 1080);
        assertEquals(1920, ultra.width());
        assertEquals(810, ultra.height());
        MediaCommandBuilder.VideoTarget square = MediaCommandBuilder.targetForVideo(2000, 2000, 1920, 1080);
        assertEquals(1080, square.width());
        assertEquals(1080, square.height());
        MediaCommandBuilder.VideoTarget fourThree = MediaCommandBuilder.targetForVideo(1440, 1080, 1920, 1080);
        assertEquals(1440, fourThree.width());
        assertEquals(1080, fourThree.height());
        assertFalse(fourThree.scaled());
        MediaCommandBuilder.VideoTarget portrait = MediaCommandBuilder.targetForVideo(1440, 1920, 1920, 1080);
        assertEquals(1080, portrait.width());
        assertEquals(1440, portrait.height());
    }

    @Test
    void target_oddDimensionsRoundedDownToEven_neverUp() {
        MediaCommandBuilder.VideoTarget target = MediaCommandBuilder.targetForVideo(1919, 1079, 1920, 1080);
        assertEquals(1918, target.width());
        assertEquals(1078, target.height());
        assertTrue(target.scaled());
        assertTrue(target.width() <= 1919 && target.height() <= 1079);
    }

    @Test
    void limits_helperRespectsOrientation() {
        assertTrue(MediaProcessingService.withinVideoLimits(1920, 1080, 1920, 1080));
        assertTrue(MediaProcessingService.withinVideoLimits(1080, 1920, 1920, 1080));
        assertTrue(MediaProcessingService.withinVideoLimits(1080, 1080, 1920, 1080));
        assertFalse(MediaProcessingService.withinVideoLimits(1920, 1920, 1920, 1080));
        assertFalse(MediaProcessingService.withinVideoLimits(1081, 1920, 1920, 1080));
        assertFalse(MediaProcessingService.withinVideoLimits(1920, 1081, 1920, 1080));
        assertFalse(MediaProcessingService.withinVideoLimits(0, 1080, 1920, 1080));
    }

    // ------------------------------------------------------------------ 视频命令

    @Test
    void videoProbeCommand_requestsJsonStreamsAndFormat() {
        List<String> cmd = MediaCommandBuilder.videoProbeCommand("ffprobe", SRC);
        assertEquals("ffprobe", cmd.get(0));
        assertTrue(hasPair(cmd, "-print_format", "json"));
        assertTrue(cmd.contains("-show_streams"));
        assertTrue(cmd.contains("-show_format"));
        assertEquals(SRC.toString(), cmd.get(cmd.size() - 1));
    }

    @Test
    void videoLandscape4k60_audio_scaleFpsAacHighCrf25FaststartNoMetadata() {
        VideoProbe probe = new VideoProbe(3840, 2160, 60.0, 120_000L, true);
        List<String> cmd = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, probe,
                1920, 1080, 30, 25, "medium", "128k");
        assertEquals("ffmpeg", cmd.get(0));
        assertTrue(cmd.contains("-nostdin"));
        assertTrue(cmd.contains("-y"));
        assertEquals("scale=1920:1080,fps=30", valueAfter(cmd, "-vf"));
        assertEquals("libx264", valueAfter(cmd, "-c:v"));
        assertEquals("medium", valueAfter(cmd, "-preset"));
        assertEquals("25", valueAfter(cmd, "-crf"));
        assertEquals("high", valueAfter(cmd, "-profile:v"));
        assertEquals("yuv420p", valueAfter(cmd, "-pix_fmt"));
        assertTrue(hasPair(cmd, "-map", "0:v:0"));
        assertTrue(hasPair(cmd, "-map", "0:a:0?"));
        assertEquals("aac", valueAfter(cmd, "-c:a"));
        assertEquals("128k", valueAfter(cmd, "-b:a"));
        assertEquals("48000", valueAfter(cmd, "-ar"));
        assertEquals("2", valueAfter(cmd, "-ac"));
        assertTrue(hasPair(cmd, "-movflags", "+faststart"));
        assertTrue(hasPair(cmd, "-map_metadata", "-1"));
        assertTrue(hasPair(cmd, "-map_chapters", "-1"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
        assertFalse(cmd.contains("-an"));
        // 绝无 shell 拼接：每个参数是独立 token，"+" 注入无意义
        assertTrue(cmd.stream().noneMatch(token -> token.contains(" && ") || token.startsWith("sh ")));
    }

    @Test
    void videoPortrait24_audio_scaleOnly_noFpsUpscale_aac() {
        VideoProbe probe = new VideoProbe(2160, 3840, 24.0, null, true);
        List<String> cmd = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, probe,
                1920, 1080, 30, 25, "medium", "128k");
        assertEquals("scale=1080:1920", valueAfter(cmd, "-vf"));
        assertFalse(cmd.contains("fps=30"), "24fps 源不应升到 30fps");
        assertTrue(cmd.contains("-c:a"));
    }

    @Test
    void videoSmall30fps_noAudio_noFilters_noAudioMap_an() {
        VideoProbe probe = new VideoProbe(1280, 720, 30.0, 5_000L, false);
        List<String> cmd = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, probe,
                1920, 1080, 30, 25, "medium", "128k");
        assertFalse(cmd.contains("-vf"), "分辨率在上限内且 fps=30 时不需要滤镜");
        assertFalse(cmd.contains("-c:a"));
        assertTrue(cmd.contains("-an"));
        assertFalse(cmd.contains("0:a:0?"));
        assertFalse(cmd.stream().anyMatch(token -> token.startsWith("scale=") || token.startsWith("fps=")));
    }

    @Test
    void videoFpsExactly30_noFpsFilter_above30AddsFpsOnly() {
        VideoProbe exactly30 = new VideoProbe(1920, 1080, 30.0, 1_000L, false);
        List<String> at30 = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, exactly30,
                1920, 1080, 30, 25, "medium", "128k");
        assertFalse(at30.contains("-vf"));

        VideoProbe slightlyOver = new VideoProbe(1920, 1080, 30001.0 / 1000.0, 1_000L, false);
        List<String> over = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, slightlyOver,
                1920, 1080, 30, 25, "medium", "128k");
        assertEquals("fps=30", valueAfter(over, "-vf"));
    }

    @Test
    void originalNameToMp4_replacesExtensionOnly() {
        assertEquals("demo.mp4", MediaCommandBuilder.originalNameToMp4("demo.webm"));
        assertEquals("my.trip.mp4", MediaCommandBuilder.originalNameToMp4("my.trip.webm"));
        assertEquals("clip.mp4", MediaCommandBuilder.originalNameToMp4("clip.mp4"));
        assertEquals("noext.mp4", MediaCommandBuilder.originalNameToMp4("noext"));
        assertEquals("unnamed.mp4", MediaCommandBuilder.originalNameToMp4("   "));
    }

    @Test
    void target_invalidDimensionsDoesNotCrash() {
        MediaCommandBuilder.VideoTarget t = MediaCommandBuilder.targetForVideo(0, 0, 1920, 1080);
        assertFalse(t.scaled());
        assertEquals(1, t.width());
    }

    @Test
    void commandBuilder_doesNotInvokeAnyTool() {
        // 纯构建，不执行外部进程；本机无 ffmpeg/ImageMagick 也能运行
        List<String> cmd = MediaCommandBuilder.videoProbeCommand("definitely-not-installed-ffprobe", SRC);
        assertEquals("definitely-not-installed-ffprobe", cmd.get(0));
        assertTrue(cmd.size() > 3);
    }
}
