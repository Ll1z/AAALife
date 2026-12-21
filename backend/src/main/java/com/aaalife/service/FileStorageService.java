package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.UUID;

/**
 * 本地文件存储：所有文件都在 UPLOAD_DIR 下，按相对 key 访问，不配置任何静态直出。
 *
 * <p>媒体：{UPLOAD_DIR}/{userId}/{uuid}.{ext}（storage_key={userId}/{uuid}.{ext}）
 * 头像：{UPLOAD_DIR}/{userId}/avatars/{uuid}.{ext}（avatar_path={userId}/avatars/{uuid}.{ext}）</p>
 */
@Slf4j
@Service
public class FileStorageService {

    private final Path root;

    public FileStorageService(AppProperties appProperties) {
        this.root = Path.of(appProperties.upload().dir()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException ex) {
            throw new IllegalStateException("无法创建上传目录: " + root, ex);
        }
        log.info("文件存储根目录: {}", root);
    }

    public Path getRoot() {
        return root;
    }

    public String newMediaKey(Long userId, String extension) {
        return userId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + extension;
    }

    public String newAvatarKey(Long userId, String extension) {
        return userId + "/avatars/" + UUID.randomUUID().toString().replace("-", "") + "." + extension;
    }

    /** 把 MultipartFile 落盘到 relativeKey 对应的位置；失败抛 50000 并清理残余文件。 */
    public Path store(MultipartFile file, String relativeKey) {
        Path target;
        try {
            target = resolve(relativeKey);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件保存失败，请稍后重试");
        }
        try {
            Files.createDirectories(target.getParent());
            file.transferTo(target);
            if (!Files.isRegularFile(target) || Files.size(target) <= 0) {
                throw new IOException("落盘文件为空或不存在");
            }
            return target;
        } catch (IOException | RuntimeException ex) {
            log.error("文件落盘失败 storageKey={}", relativeKey, ex);
            deleteQuietly(relativeKey);
            if (ex instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "文件保存失败，请稍后重试");
        }
    }

    /** 解析相对 key，保证最终路径在 UPLOAD_DIR 之内（防止路径穿越）。 */
    public Path resolve(String relativeKey) {
        if (relativeKey == null || relativeKey.isBlank()) {
            throw new IllegalArgumentException("empty storage key");
        }
        Path resolved;
        try {
            resolved = root.resolve(relativeKey).normalize();
        } catch (InvalidPathException ex) {
            throw new IllegalArgumentException("invalid storage key", ex);
        }
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IllegalArgumentException("storage key escapes upload root");
        }
        return resolved;
    }

    /** 返回可读的已存在文件；不存在/不可读/非法 key 返回 null。 */
    public Path resolveExisting(String relativeKey) {
        try {
            Path path = resolve(relativeKey);
            return Files.isRegularFile(path) && Files.isReadable(path) ? path : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** 尽力删除文件；失败只记录日志，不抛出（用于回滚清理、删除旧头像、删除素材）。 */
    public void deleteQuietly(String relativeKey) {
        if (relativeKey == null || relativeKey.isBlank()) {
            return;
        }
        try {
            Path path = resolve(relativeKey);
            boolean deleted = Files.deleteIfExists(path);
            if (deleted) {
                log.debug("已删除文件 storageKey={}", relativeKey);
            } else {
                log.debug("待删除文件不存在 storageKey={}", relativeKey);
            }
        } catch (Exception ex) {
            log.warn("删除文件失败 storageKey={}: {}", relativeKey, ex.toString());
        }
    }
}
