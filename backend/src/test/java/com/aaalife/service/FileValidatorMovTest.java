package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.MediaKind;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 第 4b 期逻辑单测：.mov（video/quicktime）白名单、ftyp/QuickTime 魔数、MIME 一致性、扩展名/accept 常量。
 */
class FileValidatorMovTest {

    private static FileValidator validator(long videoMaxBytes) {
        AppProperties props = mock(AppProperties.class);
        when(props.upload()).thenReturn(new AppProperties.Upload("./uploads", 20L * 1024 * 1024,
                videoMaxBytes, 20, "./tmp"));
        return new FileValidator(props);
    }

    private static byte[] isoBmff(String brand) {
        byte[] bytes = new byte[48];
        bytes[3] = 0x14;
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, bytes, 4, 4);
        byte[] brandBytes = brand.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(brandBytes, 0, bytes, 8, Math.min(4, brandBytes.length));
        return bytes;
    }

    private static byte[] atomAt4(String atom) {
        byte[] bytes = new byte[48];
        bytes[3] = 0x20;
        System.arraycopy(atom.getBytes(StandardCharsets.US_ASCII), 0, bytes, 4, 4);
        return bytes;
    }

    private static MockMultipartFile mov(String filename, String contentType, byte[] content) {
        return new MockMultipartFile("file", filename, contentType, content);
    }

    private static void assertCode(ErrorCode expected, Runnable action) {
        BusinessException ex = assertThrows(BusinessException.class, action::run);
        assertEquals(expected, ex.getErrorCode());
    }

    @Test
    void constants_includeMovAndQuickTimeAccept() {
        assertEquals(java.util.List.of("mp4", "webm", "mov"), FileValidator.VIDEO_EXTENSIONS);
        assertTrue(FileValidator.ACCEPT.contains("video/quicktime"));
        assertTrue(FileValidator.ACCEPT.endsWith("video/mp4,video/webm,video/quicktime"));
        assertEquals("mov", FileValidator.VIDEO_EXTENSIONS.get(2));
    }

    @Test
    void mov_ftypQtBrand_acceptedAsVideoQuicktime() {
        FileValidator.ValidatedFile f = validator(1L << 30).validate(
                mov("clip.mov", "video/quicktime", isoBmff("qt  ")));
        assertEquals(MediaKind.VIDEO, f.mediaKind());
        assertEquals("mov", f.extension());
        assertEquals("video/quicktime", f.mimeType());
        assertEquals("clip.mov", f.originalName());
    }

    @Test
    void mov_ftypIsomBrand_andOctetStreamContentType_accepted() {
        FileValidator.ValidatedFile f = validator(1L << 30).validate(
                mov("CLIP.MOV", "application/octet-stream", isoBmff("isom")));
        assertEquals("mov", f.extension());
        assertEquals("video/quicktime", f.mimeType());
        assertEquals(MediaKind.VIDEO, f.mediaKind());
    }

    @Test
    void mov_classicQuickTimeAtomsWithoutFtyp_accepted() {
        assertEquals("video/quicktime", validator(1L << 30)
                .validate(mov("old.mov", "video/quicktime", atomAt4("moov"))).mimeType());
        assertEquals("video/quicktime", validator(1L << 30)
                .validate(mov("old2.mov", "video/quicktime", atomAt4("mdat"))).mimeType());
        assertEquals("video/quicktime", validator(1L << 30)
                .validate(mov("old3.mov", "video/quicktime", atomAt4("wide"))).mimeType());
    }

    @Test
    void mov_wrongDeclaredMime_rejected41500() {
        assertCode(ErrorCode.FILE_TYPE_UNSUPPORTED, () -> validator(1L << 30)
                .validate(mov("clip.mov", "video/mp4", isoBmff("qt  "))));
    }

    @Test
    void mov_wrongMagic_rejected41500() {
        byte[] gif = "GIF89a........".getBytes(StandardCharsets.US_ASCII);
        assertCode(ErrorCode.FILE_TYPE_UNSUPPORTED, () -> validator(1L << 30)
                .validate(mov("fake.mov", "video/quicktime", gif)));
    }

    @Test
    void mp4_declaredQuickTime_rejected41500() {
        assertCode(ErrorCode.FILE_TYPE_UNSUPPORTED, () -> validator(1L << 30)
                .validate(mov("clip.mp4", "video/quicktime", isoBmff("isom"))));
    }

    @Test
    void avatarValidator_rejectsMov() {
        assertCode(ErrorCode.FILE_TYPE_UNSUPPORTED, () -> validator(1L << 30)
                .validateImage(mov("clip.mov", "video/quicktime", isoBmff("qt  "))));
    }

    @Test
    void mov_overVideoMaxBytes_rejected41300() {
        assertCode(ErrorCode.FILE_TOO_LARGE, () -> validator(16L)
                .validate(mov("big.mov", "video/quicktime", isoBmff("qt  "))));
    }
}
