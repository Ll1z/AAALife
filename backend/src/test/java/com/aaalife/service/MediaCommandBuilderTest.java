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

    /** 合规 H.264/yuv420p/AAC（或无声）探针；需要不合规字段时用全参构造覆盖。 */
    private static VideoProbe probe(int width, int height, double fps, Long durationMs, boolean hasAudio) {
        return new VideoProbe(width, height, fps, durationMs, hasAudio, "h264", "yuv420p",
                hasAudio ? "aac" : null);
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
        VideoProbe probe = probe(3840, 2160, 60.0, 120_000L, true);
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
        VideoProbe probe = probe(2160, 3840, 24.0, null, true);
        List<String> cmd = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, probe,
                1920, 1080, 30, 25, "medium", "128k");
        assertEquals("scale=1080:1920", valueAfter(cmd, "-vf"));
        assertFalse(cmd.contains("fps=30"), "24fps 源不应升到 30fps");
        assertTrue(cmd.contains("-c:a"));
    }

    @Test
    void videoSmall30fps_noAudio_noFilters_noAudioMap_an() {
        VideoProbe probe = probe(1280, 720, 30.0, 5_000L, false);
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
        VideoProbe exactly30 = probe(1920, 1080, 30.0, 1_000L, false);
        List<String> at30 = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, exactly30,
                1920, 1080, 30, 25, "medium", "128k");
        assertFalse(at30.contains("-vf"));

        VideoProbe slightlyOver = probe(1920, 1080, 30001.0 / 1000.0, 1_000L, false);
        List<String> over = MediaCommandBuilder.videoTranscodeCommand("ffmpeg", SRC, OUT, slightlyOver,
                1920, 1080, 30, 25, "medium", "128k");
        assertEquals("fps=30", valueAfter(over, "-vf"));
    }

    @Test
    void originalNameToMp4_replacesExtensionOnly() {
        assertEquals("demo.mp4", MediaCommandBuilder.originalNameToMp4("demo.webm"));
        assertEquals("clip.mp4", MediaCommandBuilder.originalNameToMp4("clip.mov"));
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

    // ------------------------------------------------------------------ 第 4b 期：remux 条件 / 命令

    @Test
    void canRemuxMain_compliantH264Yuv420pWithin1080pAnd30fpsAac() {
        assertTrue(MediaCommandBuilder.canRemuxMain(probe(1920, 1080, 30.0, 6_000L, true), 1920, 1080, 30));
        assertTrue(MediaCommandBuilder.canRemuxMain(probe(1080, 1920, 29.97, 6_000L, true), 1920, 1080, 30));
        assertTrue(MediaCommandBuilder.canRemuxMain(probe(1280, 720, 24.0, 2_000L, false), 1920, 1080, 30));
        assertTrue(MediaCommandBuilder.canRemuxMain(probe(1440, 1080, 30.0, 2_000L, true), 1920, 1080, 30));
    }

    @Test
    void canRemuxMain_rejectsHevc10bit4kHighFpsNonAacAndUnknownFps() {
        VideoProbe hevc = new VideoProbe(1920, 1080, 30.0, 6_000L, true, "hevc", "yuv420p", "aac");
        assertFalse(MediaCommandBuilder.canRemuxMain(hevc, 1920, 1080, 30), "HEVC 必须转 H.264");
        VideoProbe tenBit = new VideoProbe(1920, 1080, 30.0, 6_000L, true, "h264", "yuv420p10le", "aac");
        assertFalse(MediaCommandBuilder.canRemuxMain(tenBit, 1920, 1080, 30), "10bit 非 yuv420p 必须转码");
        assertFalse(MediaCommandBuilder.canRemuxMain(probe(3840, 2160, 30.0, 6_000L, true), 1920, 1080, 30),
                "4K 超 1080p 上限必须转码");
        assertFalse(MediaCommandBuilder.canRemuxMain(probe(1920, 1080, 60.0, 6_000L, true), 1920, 1080, 30),
                "60fps 必须转码降帧");
        VideoProbe mp3 = new VideoProbe(1920, 1080, 30.0, 6_000L, true, "h264", "yuv420p", "mp3");
        assertFalse(MediaCommandBuilder.canRemuxMain(mp3, 1920, 1080, 30), "非 AAC 音轨必须转码");
        assertFalse(MediaCommandBuilder.canRemuxMain(probe(1920, 1080, 0.0, 6_000L, true), 1920, 1080, 30),
                "fps 未知时保守转码");
        assertFalse(MediaCommandBuilder.canRemuxMain(null, 1920, 1080, 30));
    }

    @Test
    void videoRemuxCommand_isCopyNotReencode_faststartNoMetadata() {
        List<String> cmd = MediaCommandBuilder.videoRemuxCommand("ffmpeg", SRC, OUT);
        assertEquals("ffmpeg", cmd.get(0));
        assertTrue(cmd.contains("-nostdin"));
        assertTrue(cmd.contains("-y"));
        assertTrue(hasPair(cmd, "-map", "0:v:0"));
        assertTrue(hasPair(cmd, "-map", "0:a:0?"));
        assertTrue(hasPair(cmd, "-c", "copy"));
        assertTrue(hasPair(cmd, "-movflags", "+faststart"));
        assertTrue(hasPair(cmd, "-map_metadata", "-1"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
        assertFalse(cmd.contains("libx264"), "remux 不得重编码");
        assertFalse(cmd.contains("-crf"));
        assertFalse(cmd.contains("-c:v"));
        assertFalse(cmd.contains("-c:a"));
        assertFalse(cmd.contains("-vf"));
    }

    // ------------------------------------------------------------------ 第 4b 期：播放版复用 / 码率

    @Test
    void totalBitrateBps_andReuseBoundary() {
        assertEquals(1_500_000L, MediaCommandBuilder.totalBitrateBps(1_500_000L, 8_000L));
        assertEquals(1_333_333L, MediaCommandBuilder.totalBitrateBps(1_000_000L, 6_000L));
        assertEquals(0L, MediaCommandBuilder.totalBitrateBps(1_000L, null));
        assertEquals(0L, MediaCommandBuilder.totalBitrateBps(1_000L, 0L));
        // 1280x720, 1.5Mbps 边界值（file_size*8*1000/duration_ms == 1,500,000）允许复用
        assertTrue(MediaCommandBuilder.canReusePlayback(1280, 720, 1_500_000L, 8_000L, 1280, 720, 1_500_000L));
        assertFalse(MediaCommandBuilder.canReusePlayback(1280, 720, 1_500_001L, 8_000L, 1280, 720, 1_500_000L));
        // 竖屏 720x1280 允许；1080x1920 不允许
        assertTrue(MediaCommandBuilder.canReusePlayback(720, 1280, 1_000_000L, 6_000L, 1280, 720, 1_500_000L));
        assertFalse(MediaCommandBuilder.canReusePlayback(1080, 1920, 1_000_000L, 6_000L, 1280, 720, 1_500_000L));
        // 1920x1080 即使码率低也不复用（超 720p）
        assertFalse(MediaCommandBuilder.canReusePlayback(1920, 1080, 100_000L, 6_000L, 1280, 720, 1_500_000L));
        // 奇数宽高不复用（要求 even）
        assertFalse(MediaCommandBuilder.canReusePlayback(1279, 720, 1_000_000L, 6_000L, 1280, 720, 1_500_000L));
        // 方形 720x720 允许；1280x1280 超过短边 720 不允许
        assertTrue(MediaCommandBuilder.canReusePlayback(720, 720, 1_000_000L, 6_000L, 1280, 720, 1_500_000L));
        assertFalse(MediaCommandBuilder.canReusePlayback(1280, 1280, 1_000_000L, 6_000L, 1280, 720, 1_500_000L));
        // 时长未知 / 文件 0 字节不复用
        assertFalse(MediaCommandBuilder.canReusePlayback(1280, 720, 1_000_000L, null, 1280, 720, 1_500_000L));
        assertFalse(MediaCommandBuilder.canReusePlayback(1280, 720, 0L, 6_000L, 1280, 720, 1_500_000L));
    }

    @Test
    void parseBitrateBps_variants() {
        assertEquals(1_300_000L, MediaCommandBuilder.parseBitrateBps("1300k"));
        assertEquals(1_500_000L, MediaCommandBuilder.parseBitrateBps("1500k"));
        assertEquals(3_000_000L, MediaCommandBuilder.parseBitrateBps("3000K"));
        assertEquals(1_500_000L, MediaCommandBuilder.parseBitrateBps("1.5m"));
        assertEquals(1_500_000L, MediaCommandBuilder.parseBitrateBps("1500000"));
        assertEquals(0L, MediaCommandBuilder.parseBitrateBps("abc"));
        assertEquals(0L, MediaCommandBuilder.parseBitrateBps(null));
    }

    @Test
    void reasonablePlaybackBitrate() {
        // 1.5Mbps over 6s = 1,125,000 bytes → 1,500,000 bps ≤ 2×1500k → 合理
        assertTrue(MediaCommandBuilder.isReasonablePlaybackBitrate(1_125_000L, 6_000L, 1_500_000L));
        // 3Mbps（恰好 2×maxrate）允许；4Mbps 拒绝
        assertTrue(MediaCommandBuilder.isReasonablePlaybackBitrate(2_250_000L, 6_000L, 1_500_000L));
        assertFalse(MediaCommandBuilder.isReasonablePlaybackBitrate(3_000_000L, 6_000L, 1_500_000L));
        assertFalse(MediaCommandBuilder.isReasonablePlaybackBitrate(1_000_000L, null, 1_500_000L));
    }

    @Test
    void videoPlaybackCommand_720pAbrVeryfastAac128k() {
        VideoProbe main = probe(1920, 1080, 30.0, 6_000L, true);
        List<String> cmd = MediaCommandBuilder.videoPlaybackCommand("ffmpeg", SRC, OUT, main,
                1280, 720, 30, "1300k", "1500k", "3000k", "veryfast", "128k");
        assertEquals("ffmpeg", cmd.get(0));
        assertEquals("scale=1280:720", valueAfter(cmd, "-vf"));
        assertEquals("libx264", valueAfter(cmd, "-c:v"));
        assertEquals("veryfast", valueAfter(cmd, "-preset"));
        assertEquals("1300k", valueAfter(cmd, "-b:v"));
        assertEquals("1500k", valueAfter(cmd, "-maxrate"));
        assertEquals("3000k", valueAfter(cmd, "-bufsize"));
        assertEquals("high", valueAfter(cmd, "-profile:v"));
        assertEquals("yuv420p", valueAfter(cmd, "-pix_fmt"));
        assertFalse(cmd.contains("-crf"), "720p 播放版用单遍 ABR（b:v/maxrate/bufsize），不用 CRF");
        assertTrue(hasPair(cmd, "-map", "0:v:0"));
        assertTrue(hasPair(cmd, "-map", "0:a:0?"));
        assertEquals("aac", valueAfter(cmd, "-c:a"));
        assertEquals("128k", valueAfter(cmd, "-b:a"));
        assertEquals("48000", valueAfter(cmd, "-ar"));
        assertEquals("2", valueAfter(cmd, "-ac"));
        assertTrue(hasPair(cmd, "-movflags", "+faststart"));
        assertTrue(hasPair(cmd, "-map_metadata", "-1"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
    }

    @Test
    void videoPlaybackCommand_portraitSmallNoUpscale_noAudio_fpsOnlyWhenAbove30() {
        VideoProbe portrait = probe(1080, 1920, 24.0, 6_000L, false);
        List<String> cmd = MediaCommandBuilder.videoPlaybackCommand("ffmpeg", SRC, OUT, portrait,
                1280, 720, 30, "1300k", "1500k", "3000k", "veryfast", "128k");
        assertEquals("scale=720:1280", valueAfter(cmd, "-vf"));
        assertFalse(cmd.contains("fps=30"), "24fps 不升帧");
        assertTrue(cmd.contains("-an"));
        assertFalse(cmd.contains("-c:a"));
        assertFalse(cmd.contains("0:a:0?"));

        VideoProbe small = probe(960, 540, 30.0, 2_000L, false);
        List<String> smallCmd = MediaCommandBuilder.videoPlaybackCommand("ffmpeg", SRC, OUT, small,
                1280, 720, 30, "1300k", "1500k", "3000k", "veryfast", "128k");
        assertFalse(smallCmd.contains("-vf"), "已在 720p 内不放大，仅按码率重编码");

        VideoProbe highFps = probe(1920, 1080, 60.0, 6_000L, true);
        List<String> fpsCmd = MediaCommandBuilder.videoPlaybackCommand("ffmpeg", SRC, OUT, highFps,
                1280, 720, 30, "1300k", "1500k", "3000k", "veryfast", "128k");
        assertEquals("scale=1280:720,fps=30", valueAfter(fpsCmd, "-vf"));
    }

    // ------------------------------------------------------------------ 第 4b 期：封面

    @Test
    void coverTimestamp_isMinOf1sAndDurationOver3() {
        assertEquals(1.0, MediaCommandBuilder.coverTimestampSeconds(6_000L), 1e-9);
        assertEquals(1.0, MediaCommandBuilder.coverTimestampSeconds(3_000L), 1e-9);
        assertEquals(0.2, MediaCommandBuilder.coverTimestampSeconds(600L), 1e-9);
        assertEquals(0.6667, MediaCommandBuilder.coverTimestampSeconds(2_000L), 1e-3);
        assertEquals(0.0, MediaCommandBuilder.coverTimestampSeconds(0L), 1e-9);
        assertEquals(0.0, MediaCommandBuilder.coverTimestampSeconds(null), 1e-9);
    }

    @Test
    void videoCoverCommand_frameAtTimestamp_jpegQ3_640Target() {
        MediaCommandBuilder.VideoTarget target = MediaCommandBuilder.targetForVideo(1920, 1080, 640, 640);
        assertEquals(640, target.width());
        assertEquals(360, target.height());
        List<String> cmd = MediaCommandBuilder.videoCoverCommand("ffmpeg", SRC, OUT, 1.0, target.width(), target.height());
        assertEquals("ffmpeg", cmd.get(0));
        assertEquals("1.000", valueAfter(cmd, "-ss"));
        assertTrue(hasPair(cmd, "-frames:v", "1"));
        assertTrue(cmd.contains("-an"));
        assertEquals("scale=640:360", valueAfter(cmd, "-vf"));
        assertEquals("mjpeg", valueAfter(cmd, "-c:v"));
        assertEquals("3", valueAfter(cmd, "-q:v"));
        assertTrue(hasPair(cmd, "-map_metadata", "-1"));
        assertTrue(hasPair(cmd, "-f", "image2"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
        assertEquals(360, MediaCommandBuilder.targetForVideo(1080, 1920, 640, 640).width());
        assertEquals(640, MediaCommandBuilder.targetForVideo(1080, 1920, 640, 640).height());
        assertFalse(MediaCommandBuilder.targetForVideo(480, 270, 640, 640).scaled(), "小图封面不放大");
    }

    @Test
    void imageCoverCommand_640jpegWhiteFlatten_gifFirstFrame() {
        List<String> cmd = MediaCommandBuilder.imageCoverCommand("convert", SRC, "png", OUT, 640, 82);
        assertEquals("convert", cmd.get(0));
        assertEquals(SRC.toString(), cmd.get(1));
        assertTrue(cmd.contains("-auto-orient"));
        assertEquals("640x640>", valueAfter(cmd, "-resize"));
        assertTrue(hasPair(cmd, "-background", "white"));
        assertEquals("remove", valueAfter(cmd, "-alpha"));
        assertTrue(cmd.contains("-strip"));
        assertEquals("82", valueAfter(cmd, "-quality"));
        assertEquals(OUT.toString(), cmd.get(cmd.size() - 1));
        assertFalse(cmd.get(1).endsWith("[0]"));
        List<String> gifCmd = MediaCommandBuilder.imageCoverCommand("convert", SRC, "gif", OUT, 640, 82);
        assertEquals(SRC + "[0]", gifCmd.get(1), "GIF 取第一帧");
    }

    @Test
    void fitsWithin_orientationRules() {
        assertTrue(MediaCommandBuilder.fitsWithin(1280, 720, 1280, 720));
        assertTrue(MediaCommandBuilder.fitsWithin(720, 1280, 1280, 720));
        assertTrue(MediaCommandBuilder.fitsWithin(640, 640, 1280, 720));
        assertFalse(MediaCommandBuilder.fitsWithin(1280, 1280, 1280, 720));
        assertFalse(MediaCommandBuilder.fitsWithin(0, 720, 1280, 720));
    }
}
