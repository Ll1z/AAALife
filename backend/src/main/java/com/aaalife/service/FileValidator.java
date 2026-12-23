package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.FileNameUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.MediaKind;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 上传文件统一校验器（素材上传与头像上传共用）：
 * 扩展名白名单 → 声明 MIME 一致性 → 文件头魔数 → 文件大小上限。
 *
 * <p>任何一步不一致都返回 41500；超过上限返回 41300；空文件/缺文件返回 40001。
 * 最终入库的 MIME 始终取扩展名对应的标准 MIME，而不是客户端声明值。</p>
 */
@Component
@RequiredArgsConstructor
public class FileValidator {

    public static final List<String> IMAGE_EXTENSIONS = List.of("jpg", "jpeg", "png", "gif", "webp");
    public static final List<String> VIDEO_EXTENSIONS = List.of("mp4", "webm", "mov");
    public static final String ACCEPT = "image/jpeg,image/png,image/gif,image/webp,video/mp4,video/webm,video/quicktime";

    private record Spec(MediaKind kind, String mime) {
    }

    private static final Map<String, Spec> SPECS = Map.of(
            "jpg", new Spec(MediaKind.IMAGE, "image/jpeg"),
            "jpeg", new Spec(MediaKind.IMAGE, "image/jpeg"),
            "png", new Spec(MediaKind.IMAGE, "image/png"),
            "gif", new Spec(MediaKind.IMAGE, "image/gif"),
            "webp", new Spec(MediaKind.IMAGE, "image/webp"),
            "mp4", new Spec(MediaKind.VIDEO, "video/mp4"),
            "webm", new Spec(MediaKind.VIDEO, "video/webm"),
            "mov", new Spec(MediaKind.VIDEO, "video/quicktime")
    );

    private static final int MAGIC_HEAD_BYTES = 16;

    private final AppProperties appProperties;

    /** 校验通过后的文件元数据。 */
    public record ValidatedFile(MediaKind mediaKind, String extension, String mimeType,
                                String originalName, long size) {
    }

    public ValidatedFile validate(MultipartFile file) {
        return validate(file, EnumSet.allOf(MediaKind.class));
    }

    public ValidatedFile validateImage(MultipartFile file) {
        return validate(file, EnumSet.of(MediaKind.IMAGE));
    }

    private ValidatedFile validate(MultipartFile file, Set<MediaKind> allowedKinds) {
        if (file == null) {
            throw BusinessException.validation("file", "请选择要上传的文件");
        }
        if (file.isEmpty() || file.getSize() <= 0) {
            throw BusinessException.validation("file", "文件不能为空");
        }

        String rawName = file.getOriginalFilename();
        String cleanedName = FileNameUtils.cleanOriginalName(rawName);
        String extension = FileNameUtils.extensionOf(cleanedName);
        Spec spec = extension == null ? null : SPECS.get(extension);
        boolean imageOnly = allowedKinds.size() == 1 && allowedKinds.contains(MediaKind.IMAGE);
        if (spec == null || !allowedKinds.contains(spec.kind())) {
            throw unsupported(imageOnly
                    ? "文件类型不支持：头像仅支持 jpg、jpeg、png、gif、webp 图片"
                    : "文件类型不支持：仅支持 jpg、jpeg、png、gif、webp、mp4、webm、mov");
        }

        // 2) 声明 MIME：空或 application/octet-stream 视为未声明；否则必须与扩展名标准 MIME 一致
        String declaredMime = normalizeMime(file.getContentType());
        if (declaredMime != null && !declaredMime.equals("application/octet-stream")
                && !declaredMime.equals(spec.mime())) {
            throw unsupported("声明的 MIME 类型与文件扩展名不一致");
        }

        // 3) 文件头魔数
        byte[] head = readHead(file);
        if (!magicMatches(extension, head)) {
            throw unsupported("文件内容与扩展名不一致（文件头魔数校验失败）");
        }

        // 4) 大小上限（-1 表示视频不限）
        long size = file.getSize();
        if (spec.kind() == MediaKind.IMAGE) {
            long max = appProperties.upload().imageMaxBytes();
            if (max >= 0 && size > max) {
                throw tooLarge("图片大小超过限制（最大 " + max + " 字节）");
            }
        } else {
            long max = appProperties.upload().videoMaxBytes();
            if (max >= 0 && size > max) {
                throw tooLarge("视频大小超过限制（最大 " + max + " 字节）");
            }
        }

        String originalName = FileNameUtils.finalizeOriginalName(cleanedName, extension);
        return new ValidatedFile(spec.kind(), extension, spec.mime(), originalName, size);
    }

    private byte[] readHead(MultipartFile file) {
        try (InputStream inputStream = file.getInputStream()) {
            return inputStream.readNBytes(MAGIC_HEAD_BYTES);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取上传文件失败，请稍后重试");
        }
    }

    private String normalizeMime(String contentType) {
        if (contentType == null) {
            return null;
        }
        int semicolon = contentType.indexOf(';');
        String mime = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType)
                .trim().toLowerCase(Locale.ROOT);
        return mime.isEmpty() ? null : mime;
    }

    private boolean magicMatches(String ext, byte[] head) {
        return switch (ext) {
            case "jpg", "jpeg" -> bytesAt(head, 0, 0xFF, 0xD8, 0xFF);
            case "png" -> bytesAt(head, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A);
            case "gif" -> asciiAt(head, 0, "GIF87a") || asciiAt(head, 0, "GIF89a");
            case "webp" -> asciiAt(head, 0, "RIFF") && asciiAt(head, 8, "WEBP");
            // ISO BMFF：前 4 字节为 box size，偏移 4 起为 "ftyp"
            case "mp4" -> asciiAt(head, 4, "ftyp");
            case "webm" -> bytesAt(head, 0, 0x1A, 0x45, 0xDF, 0xA3);
            // .mov（QuickTime / ISO BMFF）：ftyp@4（含 qt 品牌）；另兼容无 ftyp 的经典 QuickTime 顶层 atom
            case "mov" -> asciiAt(head, 4, "ftyp")
                    || asciiAt(head, 4, "moov") || asciiAt(head, 4, "mdat")
                    || asciiAt(head, 4, "wide") || asciiAt(head, 4, "free");
            default -> false;
        };
    }

    private boolean asciiAt(byte[] data, int offset, String ascii) {
        byte[] expected = ascii.getBytes(StandardCharsets.US_ASCII);
        return bytesAt(data, offset, toUnsigned(expected));
    }

    private int[] toUnsigned(byte[] bytes) {
        int[] values = new int[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            values[i] = bytes[i] & 0xFF;
        }
        return values;
    }

    private boolean bytesAt(byte[] data, int offset, int... expected) {
        if (data == null || offset < 0 || offset + expected.length > data.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((data[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }

    private BusinessException unsupported(String message) {
        return new BusinessException(ErrorCode.FILE_TYPE_UNSUPPORTED, message);
    }

    private BusinessException tooLarge(String message) {
        return new BusinessException(ErrorCode.FILE_TOO_LARGE, message);
    }
}
