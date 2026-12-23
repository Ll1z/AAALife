package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.RangeNotSatisfiableException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;

/**
 * 素材二进制输出（stream / download / avatar）：
 * - stream：inline、Accept-Ranges: bytes、单段 Range → 206 + Content-Range、nosniff、Cache-Control: private, no-cache；
 * - download：RFC 5987 的 attachment; filename*=UTF-8''...；
 * - 管理员后台（第 3 期）复用同一套 Range/字节输出逻辑，仅把 Cache-Control 覆盖为 no-store（docs/13 §3）；
 * - avatar：公开图片流，Cache-Control: no-cache。
 *
 * <p>所有权限校验都在调用本类之前由 MediaService / UserService 完成；本类只负责字节输出。
 * 使用 FileChannel 分块写出，2GiB 视频不会整文件读入内存。</p>
 */
@Slf4j
@Component
public class MediaStreamWriter {

    private static final int BUFFER_SIZE = 64 * 1024;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final String RFC5987_ATTR_CHARS = "!#$&+-.^_`|~";

    private record ByteRange(long start, long end) {
    }

    // ------------------------------------------------------------------ stream

    public void writeStream(HttpServletRequest request, HttpServletResponse response,
                            MediaService.MediaContent content) {
        writeStream(request, response, content, "private, no-cache");
    }

    /**
     * 允许调用方指定 Cache-Control（管理员后台传 "no-store"）；Range 解析、状态码、安全头与写字节逻辑完全共用。
     */
    public void writeStream(HttpServletRequest request, HttpServletResponse response,
                            MediaService.MediaContent content, String cacheControl) {
        // 先解析 Range（不可满足会抛 416，此时尚未写任何响应头/字节）
        ByteRange range = resolveRange(request.getHeader(HttpHeaders.RANGE), content.size());
        FileChannel channel = openChannel(content.path(), content.media().getId());
        try (channel) {
            response.setContentType(content.media().getMimeType());
            response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CACHE_CONTROL, cacheControl);

            long start;
            long length;
            if (range == null) {
                response.setStatus(HttpServletResponse.SC_OK);
                start = 0;
                length = content.size();
            } else {
                response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
                start = range.start();
                length = range.end() - range.start() + 1;
                response.setHeader(HttpHeaders.CONTENT_RANGE,
                        "bytes " + range.start() + "-" + range.end() + "/" + content.size());
            }
            response.setContentLengthLong(length);
            OutputStream out = response.getOutputStream();
            copy(channel, out, start, length);
            out.flush();
        } catch (IOException ex) {
            // 客户端中途断开（视频拖动/取消）或磁盘读错误：响应可能已提交，不能再写 JSON，只记录日志
            log.warn("stream 输出中断 mediaId={}: {}", content.media().getId(), ex.toString());
        }
    }

    // ------------------------------------------------------------------ download

    public void writeDownload(HttpServletResponse response, MediaService.MediaContent content) {
        writeDownload(response, content, "private, no-cache");
    }

    /** 管理员后台下载：与第 1 期相同的 attachment/文件名安全头，仅 Cache-Control 为 no-store。 */
    public void writeDownload(HttpServletResponse response, MediaService.MediaContent content, String cacheControl) {
        FileChannel channel = openChannel(content.path(), content.media().getId());
        try (channel) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(content.media().getMimeType());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename*=UTF-8''" + encodeRfc5987(content.media().getOriginalName()));
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CACHE_CONTROL, cacheControl);
            response.setContentLengthLong(content.size());
            OutputStream out = response.getOutputStream();
            copy(channel, out, 0, content.size());
            out.flush();
        } catch (IOException ex) {
            log.warn("download 输出中断 mediaId={}: {}", content.media().getId(), ex.toString());
        }
    }

    // ------------------------------------------------------------------ avatar

    // ------------------------------------------------------------------ cover（第 4b 期）

    /**
     * 封面输出（独立 JPEG；不支持 Range，忽略 Range 头返回完整 200）：
     * Content-Type=cover_mime（统一 image/jpeg）、Content-Length、X-Content-Type-Options: nosniff、
     * Cache-Control 由调用方指定（普通端 "private, no-cache"；管理员 "no-store"）。
     */
    public void writeCover(HttpServletResponse response, MediaService.CoverContent cover, String cacheControl) {
        FileChannel channel = openChannel(cover.path(), cover.media().getId());
        try (channel) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(cover.mimeType());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CACHE_CONTROL, cacheControl);
            response.setContentLengthLong(cover.size());
            OutputStream out = response.getOutputStream();
            copy(channel, out, 0, cover.size());
            out.flush();
        } catch (IOException ex) {
            // 客户端断开/磁盘错误：响应可能已提交，只记录日志
            log.warn("cover 输出中断 mediaId={}: {}", cover.media().getId(), ex.toString());
        }
    }

    // ------------------------------------------------------------------ avatar

    public void writeAvatar(HttpServletResponse response, UserService.AvatarFile avatar) {
        FileChannel channel;
        try {
            channel = FileChannel.open(avatar.path(), StandardOpenOption.READ);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.AVATAR_NOT_FOUND, "头像文件不存在");
        }
        try (channel) {
            long size = channel.size();
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType(avatar.mimeType());
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
            response.setContentLengthLong(size);
            OutputStream out = response.getOutputStream();
            copy(channel, out, 0, size);
            out.flush();
        } catch (IOException ex) {
            log.warn("avatar 输出中断: {}", ex.toString());
        }
    }

    // ------------------------------------------------------------------ Range 解析

    /**
     * 解析单段 bytes Range：
     * - 无 Range / 非 bytes 单位 / 多段 Range（逗号）/ 语法无法识别 → 返回 null（按 RFC 忽略 Range，返回完整 200）；
     * - 语法为 Range 但不可满足（start≥size、suffix=0、end<start、数字格式错误）→ 抛 416。
     */
    private ByteRange resolveRange(String header, long size) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String value = header.trim();
        if (value.length() <= 6 || !value.regionMatches(true, 0, "bytes=", 0, 6)) {
            return null;
        }
        String spec = value.substring(6).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (startPart.isEmpty()) {
                if (endPart.isEmpty()) {
                    return null;
                }
                long suffix = Long.parseLong(endPart);
                if (suffix <= 0 || size <= 0) {
                    throw new RangeNotSatisfiableException(size);
                }
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(startPart);
                if (start < 0 || start >= size) {
                    throw new RangeNotSatisfiableException(size);
                }
                if (endPart.isEmpty()) {
                    end = size - 1;
                } else {
                    end = Long.parseLong(endPart);
                    if (end < start) {
                        throw new RangeNotSatisfiableException(size);
                    }
                    end = Math.min(end, size - 1);
                }
            }
            return new ByteRange(start, end);
        } catch (NumberFormatException ex) {
            throw new RangeNotSatisfiableException(size);
        }
    }

    // ------------------------------------------------------------------ 输出 helpers

    private FileChannel openChannel(java.nio.file.Path path, Long mediaId) {
        try {
            return FileChannel.open(path, StandardOpenOption.READ);
        } catch (IOException ex) {
            log.warn("打开素材文件失败 mediaId={}: {}", mediaId, ex.toString());
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "素材文件不存在");
        }
    }

    private void copy(FileChannel channel, OutputStream out, long start, long length) throws IOException {
        if (length <= 0) {
            return;
        }
        channel.position(start);
        ByteBuffer buffer = ByteBuffer.allocate(BUFFER_SIZE);
        long remaining = length;
        while (remaining > 0) {
            buffer.clear();
            buffer.limit((int) Math.min(BUFFER_SIZE, remaining));
            int read = channel.read(buffer);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                continue;
            }
            out.write(buffer.array(), 0, read);
            remaining -= read;
        }
    }

    /**
     * RFC 5987 编码（filename*=UTF-8''...）：仅保留 attr-char，其余按 UTF-8 字节 %XX 编码。
     * 同时天然防御 CR/LF 等响应头注入字符。
     */
    public static String encodeRfc5987(String value) {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        StringBuilder builder = new StringBuilder(bytes.length + 16);
        for (byte item : bytes) {
            int c = item & 0xFF;
            boolean attrChar = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || (c < 128 && RFC5987_ATTR_CHARS.indexOf(c) >= 0);
            if (attrChar) {
                builder.append((char) c);
            } else {
                builder.append('%').append(HEX[c >> 4]).append(HEX[c & 0x0F]);
            }
        }
        return builder.toString();
    }
}
