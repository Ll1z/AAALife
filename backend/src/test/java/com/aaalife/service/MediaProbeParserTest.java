package com.aaalife.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第 4 期逻辑单测：ffprobe JSON / identify 输出解析。 */
class MediaProbeParserTest {

    @Test
    void parseVideoProbe_withAudioAndAvgFpsAndFormatDuration() {
        String json = """
                {
                  "streams": [
                    {"codec_type":"video","codec_name":"h264","pix_fmt":"yuv420p","width":1920,"height":1080,
                     "avg_frame_rate":"30000/1001","r_frame_rate":"30/1","duration":"5.100000","disposition":{"attached_pic":0}},
                    {"codec_type":"audio","codec_name":"aac","channels":2}
                  ],
                  "format": {"duration":"5.005000"}
                }
                """;
        VideoProbe probe = MediaProbeParser.parseVideoProbe(json);
        assertEquals(1920, probe.width());
        assertEquals(1080, probe.height());
        assertEquals(29.970, probe.fps(), 0.001);
        assertEquals(5005L, probe.durationMs());
        assertTrue(probe.hasAudio());
        assertEquals("h264", probe.videoCodec());
        assertEquals("yuv420p", probe.pixFmt());
        assertEquals("aac", probe.audioCodec());
        assertTrue(probe.isH264Yuv420p());
        assertTrue(probe.isAacOrNoAudio());
    }

    @Test
    void parseVideoProbe_noAudio_fallbackRFrameRateAndStreamDuration() {
        String json = """
                {"streams":[{"codec_type":"video","codec_name":"h264","pix_fmt":"yuv420p","width":1080,"height":1920,
                  "avg_frame_rate":"0/0","r_frame_rate":"25/1","duration":"12.500"}],
                 "format":{}}
                """;
        VideoProbe probe = MediaProbeParser.parseVideoProbe(json);
        assertEquals(1080, probe.width());
        assertEquals(1920, probe.height());
        assertEquals(25.0, probe.fps(), 0.0001);
        assertEquals(12_500L, probe.durationMs());
        assertFalse(probe.hasAudio());
        assertNull(probe.audioCodec());
        assertTrue(probe.isAacOrNoAudio());
    }

    @Test
    void parseVideoProbe_skipsAttachedCoverArt() {
        String json = """
                {"streams":[
                  {"codec_type":"video","codec_name":"mjpeg","pix_fmt":"yuvj420p","width":600,"height":600,"avg_frame_rate":"0/0",
                   "disposition":{"attached_pic":1}},
                  {"codec_type":"video","codec_name":"hevc","pix_fmt":"yuv420p10le","width":3840,"height":2160,"avg_frame_rate":"60/1"},
                  {"codec_type":"audio","codec_name":"aac"}
                ],"format":{"duration":"1.5"}}
                """;
        VideoProbe probe = MediaProbeParser.parseVideoProbe(json);
        assertEquals(3840, probe.width());
        assertEquals(2160, probe.height());
        assertEquals(60.0, probe.fps(), 0.0001);
        assertEquals(1500L, probe.durationMs());
        assertTrue(probe.hasAudio());
        assertEquals("hevc", probe.videoCodec());
        assertEquals("yuv420p10le", probe.pixFmt());
        assertEquals("aac", probe.audioCodec());
        assertFalse(probe.isH264Yuv420p(), "HEVC 10bit 不可 remux");
    }

    @Test
    void parseVideoProbe_invalidOrNoVideo_throws() {
        assertThrows(IllegalArgumentException.class, () -> MediaProbeParser.parseVideoProbe(null));
        assertThrows(IllegalArgumentException.class, () -> MediaProbeParser.parseVideoProbe("not json"));
        assertThrows(IllegalArgumentException.class,
                () -> MediaProbeParser.parseVideoProbe("{\"streams\":[{\"codec_type\":\"audio\"}]}"));
        assertThrows(IllegalArgumentException.class,
                () -> MediaProbeParser.parseVideoProbe("{\"streams\":[{\"codec_type\":\"video\",\"width\":0,\"height\":1080}]}"));
    }

    @Test
    void parseFps_variants() {
        assertEquals(30.0, MediaProbeParser.parseFps("30/1"), 0.0001);
        assertEquals(29.97, MediaProbeParser.parseFps("30000/1001"), 0.001);
        assertEquals(24.0, MediaProbeParser.parseFps("24"), 0.0001);
        assertEquals(0.0, MediaProbeParser.parseFps("0/0"));
        assertEquals(0.0, MediaProbeParser.parseFps("abc"));
        assertEquals(0.0, MediaProbeParser.parseFps(""));
        assertEquals(0.0, MediaProbeParser.parseFps(null));
        assertEquals(0.0, MediaProbeParser.parseFps("-30/1"));
    }

    @Test
    void parseIdentify_firstFrameAndMultipleLines() {
        assertArrayEquals(new int[]{1920, 1080}, MediaProbeParser.parseIdentifyDimensions("1920 1080\n"));
        assertArrayEquals(new int[]{640, 480}, MediaProbeParser.parseIdentifyDimensions("640 480\n640 480\n"));
        assertArrayEquals(new int[]{1080, 1920}, MediaProbeParser.parseIdentifyDimensions("\n 1080   1920 \r\n"));
        assertThrows(IllegalArgumentException.class, () -> MediaProbeParser.parseIdentifyDimensions(""));
        assertThrows(IllegalArgumentException.class, () -> MediaProbeParser.parseIdentifyDimensions("abc def\n"));
        assertThrows(IllegalArgumentException.class, () -> MediaProbeParser.parseIdentifyDimensions("0 100\n"));
    }

    @Test
    void parseDuration_handlesInvalid() {
        assertEquals(5000L, MediaProbeParser.parseDurationMs("5.000000"));
        assertNull(MediaProbeParser.parseDurationMs("0"));
        assertNull(MediaProbeParser.parseDurationMs("N/A"));
        assertNull(MediaProbeParser.parseDurationMs(null));
    }

    @Test
    void parseVideoProbe_nonAacAudio_isNotAacOrNoAudio() {
        String json = """
                {"streams":[
                  {"codec_type":"video","codec_name":"h264","pix_fmt":"yuv420p","width":1920,"height":1080,
                   "avg_frame_rate":"30/1"},
                  {"codec_type":"audio","codec_name":"mp3"}
                ],"format":{"duration":"3.0"}}
                """;
        VideoProbe probe = MediaProbeParser.parseVideoProbe(json);
        assertTrue(probe.hasAudio());
        assertEquals("mp3", probe.audioCodec());
        assertFalse(probe.isAacOrNoAudio());
    }
}
