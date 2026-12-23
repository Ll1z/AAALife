package com.aaalife.service;

import com.aaalife.config.AppProperties;
import com.aaalife.domain.Media;
import com.aaalife.domain.MediaKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 第 4b 期逻辑单测（mock 外部命令，不依赖本机 ffmpeg/ImageMagick）：
 * - 合规 720p 小视频：main 仅 remux copy；playback 复用 main（不再编码）；封面生成成功；
 * - 4K60 HEVC：main 转码；playback/封面失败时 best-effort 降级（主文件成功仍返回 Outcome，不抛失败）；
 * - main 失败才抛 MediaProcessException，并清理 main 临时产物；
 * - 1080p 高码率 main 生成独立 720p playback 文件（非复用）。
 */
class MediaProcessingServicePhase4bTest {

    @TempDir
    Path tempDir;

    static AppProperties.Media mediaConfig(Path tmpDir) {
        return new AppProperties.Media(true, "ffmpeg", "ffprobe", "convert", "identify",
                1920, 1920, 1080, 30, 25, "medium", "128k", 86, 84, 2000,
                120, 60, tmpDir.resolve("processing").toString(),
                1280, 720, "1300k", "1500k", "3000k", "128k", "veryfast", 1_500_000L);
    }

    private static String videoJson(int width, int height, String fps, String codec, String pixFmt,
                                    String audioCodec, String duration) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"streams\":[{\"codec_type\":\"video\",\"codec_name\":\"").append(codec)
                .append("\",\"pix_fmt\":\"").append(pixFmt).append("\",\"width\":").append(width)
                .append(",\"height\":").append(height).append(",\"avg_frame_rate\":\"").append(fps)
                .append("\",\"r_frame_rate\":\"").append(fps).append("\"}");
        if (audioCodec != null) {
            sb.append(",{\"codec_type\":\"audio\",\"codec_name\":\"").append(audioCodec).append("\"}");
        }
        sb.append("],\"format\":{\"duration\":\"").append(duration).append("\"}}");
        return sb.toString();
    }

    private static Media videoMedia(long id, long sourceSize) {
        Media media = new Media();
        media.setId(id);
        media.setUserId(5L);
        media.setMediaType(MediaKind.VIDEO);
        media.setOriginalName("clip.mov");
        media.setStorageKey("5/clip-" + id + ".mov");
        media.setMimeType("video/quicktime");
        media.setFileSize(sourceSize);
        media.setOriginalSize(sourceSize);
        return media;
    }

    private static ExternalCommandRunner.Result ok(String stdout, long ms) {
        return new ExternalCommandRunner.Result(0, stdout == null ? "" : stdout, "", false, ms);
    }

    private static ExternalCommandRunner.Result fail(int exit, String stderr) {
        return new ExternalCommandRunner.Result(exit, "", stderr, false, 10);
    }

    private static Path lastArg(List<String> cmd) {
        return Path.of(cmd.get(cmd.size() - 1));
    }

    private static long countMediaTemps(Path dir) throws IOException {
        Path processing = dir.resolve("processing");
        if (!Files.isDirectory(processing)) {
            return 0;
        }
        try (var stream = Files.list(processing)) {
            return stream.filter(p -> p.getFileName().toString().startsWith("banmu-media-")).count();
        }
    }

    @Test
    void compliant720pSmall_remuxCopy_reuseMainPlayback_coverSuccess() throws IOException {
        Path source = tempDir.resolve("src.mp4");
        Files.write(source, new byte[200_000]);
        Media media = videoMedia(101L, 200_000L);
        AppProperties props = mock(AppProperties.class);
        when(props.media()).thenReturn(mediaConfig(tempDir));
        ExternalCommandRunner runner = mock(ExternalCommandRunner.class);
        Map<String, List<String>> commands = new HashMap<>();
        AtomicInteger playbackCalls = new AtomicInteger();
        when(runner.run(anyList(), anyLong(), anyString())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            List<String> cmd = inv.getArgument(0);
            String label = inv.getArgument(2);
            commands.put(label, cmd);
            return switch (label) {
                case "ffprobe-probe" -> ok(videoJson(1280, 720, "30/1", "h264", "yuv420p", "aac", "2.0"), 5);
                case "ffmpeg-remux" -> {
                    Files.write(lastArg(cmd), new byte[100_000]);
                    yield ok("", 20);
                }
                case "ffprobe-validate" -> ok(videoJson(1280, 720, "30/1", "h264", "yuv420p", "aac", "2.0"), 5);
                case "ffmpeg-cover" -> {
                    Files.write(lastArg(cmd), new byte[20_000]);
                    yield ok("", 10);
                }
                case "identify-cover" -> ok("640 360\n", 5);
                case "ffmpeg-playback" -> {
                    playbackCalls.incrementAndGet();
                    yield fail(1, "should not encode playback when main reusable");
                }
                default -> fail(1, "unexpected label " + label);
            };
        });
        MediaProcessingService service = new MediaProcessingService(props, runner);

        MediaProcessingService.Outcome out = service.process(media, source);

        assertTrue(out.replacedFile());
        assertNotNull(out.outputFile());
        assertTrue(Files.isRegularFile(out.outputFile()));
        assertEquals(100_000L, out.newFileSize());
        assertEquals("clip.mp4", out.originalName());
        assertEquals("video/mp4", out.mimeType());
        assertEquals(1280, out.width());
        assertEquals(720, out.height());
        assertEquals(2000L, out.durationMs());
        // main 仅 remux copy，不重编码
        assertTrue(commands.get("ffmpeg-remux").contains("copy"));
        assertFalse(commands.containsKey("ffmpeg"));
        assertFalse(commands.get("ffmpeg-remux").contains("libx264"));
        // playback 复用 main：无 playback 命令、无临时播放文件
        assertNotNull(out.playback());
        assertTrue(out.playback().reuseMain());
        assertEquals(100_000L, out.playback().size());
        assertEquals(1280, out.playback().width());
        assertEquals(720, out.playback().height());
        assertNull(out.playback().outputFile());
        assertEquals(0, playbackCalls.get());
        // 封面成功
        assertNotNull(out.cover());
        assertEquals(20_000L, out.cover().size());
        assertEquals("image/jpeg", out.cover().mimeType());
        assertEquals(640, out.cover().width());
        assertEquals(360, out.cover().height());
        assertTrue(Files.isRegularFile(out.cover().outputFile()));
        // 封面抽帧时间约 min(1.0s, duration/3) = 0.6667s
        assertEquals("0.667", commands.get("ffmpeg-cover").get(commands.get("ffmpeg-cover").indexOf("-ss") + 1));
    }

    @Test
    void hevc4k60_transcodeMain_playbackAndCoverFail_bestEffortDegrade_notThrow() throws IOException {
        Path source = tempDir.resolve("src.mov");
        Files.write(source, new byte[400_000]);
        Media media = videoMedia(102L, 400_000L);
        AppProperties props = mock(AppProperties.class);
        when(props.media()).thenReturn(mediaConfig(tempDir));
        ExternalCommandRunner runner = mock(ExternalCommandRunner.class);
        Map<String, List<String>> commands = new HashMap<>();
        when(runner.run(anyList(), anyLong(), anyString())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            List<String> cmd = inv.getArgument(0);
            String label = inv.getArgument(2);
            commands.put(label, cmd);
            return switch (label) {
                case "ffprobe-probe" -> ok(videoJson(3840, 2160, "60/1", "hevc", "yuv420p10le", "aac", "6.0"), 5);
                case "ffmpeg" -> {
                    Files.write(lastArg(cmd), new byte[250_000]);
                    yield ok("", 30);
                }
                case "ffprobe-validate" -> ok(videoJson(1920, 1080, "30/1", "h264", "yuv420p", "aac", "6.0"), 5);
                case "ffmpeg-cover" -> fail(1, "cover extractor failed");
                case "ffmpeg-playback" -> fail(1, "playback aborted");
                default -> fail(1, "unexpected label " + label);
            };
        });
        MediaProcessingService service = new MediaProcessingService(props, runner);

        MediaProcessingService.Outcome out = service.process(media, source);

        // main 转码成功：HEVC→H.264，1080p，30fps 上限，AAC；仍是 READY 候选（不抛异常）
        assertTrue(out.replacedFile());
        assertNotNull(out.outputFile());
        assertEquals(250_000L, out.newFileSize());
        assertEquals(1920, out.width());
        assertEquals(1080, out.height());
        assertEquals(6000L, out.durationMs());
        assertTrue(commands.containsKey("ffmpeg"), "HEVC 4K 必须走转码而非 remux");
        assertFalse(commands.containsKey("ffmpeg-remux"));
        assertTrue(commands.get("ffmpeg").contains("libx264"));
        // playback/cover 都尝试了，但失败后仅降级为 null，不影响 main 成功
        assertTrue(commands.containsKey("ffmpeg-playback"));
        assertTrue(commands.containsKey("ffmpeg-cover"));
        assertNull(out.playback(), "播放版失败 best-effort → null（stream 回退 main）");
        assertNull(out.cover(), "封面失败 best-effort → null（coverUrl=null）");
        // 没有遗留 banmu-media 临时文件（失败的 playback/cover 临时文件已清理；main 临时文件返回给 worker）
        assertEquals(1, countMediaTemps(tempDir));
    }

    @Test
    void mainRemuxFails_throwsSafeMessage_andCleansTemp() throws IOException {
        Path source = tempDir.resolve("broken.mp4");
        Files.write(source, new byte[50_000]);
        Media media = videoMedia(103L, 50_000L);
        AppProperties props = mock(AppProperties.class);
        when(props.media()).thenReturn(mediaConfig(tempDir));
        ExternalCommandRunner runner = mock(ExternalCommandRunner.class);
        AtomicInteger coverCalls = new AtomicInteger();
        when(runner.run(anyList(), anyLong(), anyString())).thenAnswer(inv -> {
            String label = inv.getArgument(2);
            return switch (label) {
                case "ffprobe-probe" -> ok(videoJson(1920, 1080, "30/1", "h264", "yuv420p", "aac", "6.0"), 5);
                case "ffmpeg-remux" -> fail(1, "moov atom not found");
                case "ffmpeg-cover" -> {
                    coverCalls.incrementAndGet();
                    yield fail(1, "must not be called");
                }
                default -> fail(1, "unexpected " + label);
            };
        });
        MediaProcessingService service = new MediaProcessingService(props, runner);

        MediaProcessException ex = assertThrows(MediaProcessException.class, () -> service.process(media, source));
        assertEquals("视频转码失败，请稍后重试", ex.getUserMessage());
        assertTrue(ex.getUserMessage().length() <= 255);
        assertTrue(ex.getStderrTail() != null && ex.getStderrTail().contains("moov atom not found"));
        assertEquals(0, coverCalls.get(), "main 失败后不应尝试封面");
        assertEquals(0, countMediaTemps(tempDir), "main 临时产物必须清理");
    }

    @Test
    void highBitrate1080pMain_encodesSeparate720pPlayback() throws IOException {
        Path source = tempDir.resolve("src.mp4");
        Files.write(source, new byte[2_000_000]);
        Media media = videoMedia(104L, 2_000_000L);
        AppProperties props = mock(AppProperties.class);
        when(props.media()).thenReturn(mediaConfig(tempDir));
        ExternalCommandRunner runner = mock(ExternalCommandRunner.class);
        Map<String, List<String>> commands = new HashMap<>();
        when(runner.run(anyList(), anyLong(), anyString())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            List<String> cmd = inv.getArgument(0);
            String label = inv.getArgument(2);
            commands.put(label, cmd);
            return switch (label) {
                case "ffprobe-probe" -> ok(videoJson(1920, 1080, "30/1", "h264", "yuv420p", "aac", "6.0"), 5);
                case "ffmpeg-remux" -> {
                    Files.write(lastArg(cmd), new byte[2_000_000]);
                    yield ok("", 20);
                }
                case "ffprobe-validate" -> ok(videoJson(1920, 1080, "30/1", "h264", "yuv420p", "aac", "6.0"), 5);
                case "ffmpeg-playback" -> {
                    Files.write(lastArg(cmd), new byte[1_000_000]);
                    yield ok("", 20);
                }
                case "ffprobe-validate-playback" -> ok(videoJson(1280, 720, "30/1", "h264", "yuv420p", "aac", "6.0"), 5);
                case "ffmpeg-cover" -> fail(1, "no cover in this test");
                default -> fail(1, "unexpected " + label);
            };
        });
        MediaProcessingService service = new MediaProcessingService(props, runner);

        MediaProcessingService.Outcome out = service.process(media, source);

        // main remux 成功（2MB / 6s ≈ 2.67Mbps，超 1.5Mbps 不能复用）→ 独立编码 720p playback
        assertTrue(out.replacedFile());
        assertNotNull(out.playback());
        assertFalse(out.playback().reuseMain());
        assertEquals(1_000_000L, out.playback().size());
        assertEquals(1280, out.playback().width());
        assertEquals(720, out.playback().height());
        assertNotNull(out.playback().outputFile());
        assertTrue(Files.isRegularFile(out.playback().outputFile()));
        assertNull(out.cover());
        List<String> pb = commands.get("ffmpeg-playback");
        assertTrue(pb.contains("1300k") && pb.contains("1500k") && pb.contains("3000k"));
        assertTrue(pb.contains("veryfast"));
        assertTrue(pb.contains("scale=1280:720"));
        assertFalse(pb.contains("-crf"));
        assertTrue(commands.get("ffmpeg-remux").contains("copy"));
    }
}
