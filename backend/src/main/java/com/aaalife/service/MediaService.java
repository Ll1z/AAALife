package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.FieldErrorCollector;
import com.aaalife.common.FileNameUtils;
import com.aaalife.common.PageResult;
import com.aaalife.common.TextUtils;
import com.aaalife.common.TimeUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.Media;
import com.aaalife.domain.MediaKind;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.domain.User;
import com.aaalife.domain.Visibility;
import com.aaalife.dto.media.MediaDeleteResponse;
import com.aaalife.dto.media.MediaListQuery;
import com.aaalife.dto.media.MediaOwnerVO;
import com.aaalife.dto.media.MediaVO;
import com.aaalife.dto.media.UpdateMediaRequest;
import com.aaalife.mapper.MediaMapper;
import com.aaalife.mapper.UserMapper;
import com.aaalife.permission.MediaPermissionService;
import com.aaalife.permission.MediaProcessAccessPolicy;
import com.aaalife.security.LoginUser;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 素材核心服务：上传、详情、列表（三档可见性过滤）、编辑、删除、预览/下载的鉴权与文件定位。
 * 所有可见性/管理权判断统一委托 {@link MediaPermissionService}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaService {

    private final MediaMapper mediaMapper;
    private final UserMapper userMapper;
    private final UserService userService;
    private final MediaPermissionService mediaPermissionService;
    private final FileValidator fileValidator;
    private final FileStorageService fileStorageService;
    private final UserAssembler userAssembler;
    private final AppProperties appProperties;
    private final SystemMonitorService systemMonitorService;

    /** 通过权限校验并定位到磁盘文件的素材内容描述。 */
    public record MediaContent(Media media, Path path, long size) {
    }

    /** 第 4b 期：封面读取结果（独立 JPEG 文件；mime 取 cover_mime，缺省 image/jpeg）。 */
    public record CoverContent(Media media, Path path, long size, String mimeType) {
    }

    // ------------------------------------------------------------------ 详情

    public MediaVO getDetail(LoginUser viewer, Long id) {
        Media media = mediaMapper.selectById(id);
        assertContentReadable(viewer, media);
        return toVO(media);
    }

    // ------------------------------------------------------------------ 主页列表（三档权限过滤）

    public PageResult<MediaVO> listUserMedia(LoginUser viewer, String username, MediaListQuery query) {
        User owner = userService.getPublicUserOrThrow(username);

        // 唯一可见性来源：统一权限工具
        Set<Visibility> visibleVisibilities = mediaPermissionService.resolveListVisibilities(viewer, owner);
        List<String> visibleNames = visibleVisibilities.stream().map(Enum::name).toList();

        LambdaQueryWrapper<Media> wrapper = new LambdaQueryWrapper<Media>()
                .eq(Media::getUserId, owner.getId())
                .in(Media::getVisibility, visibleNames);
        // 第 4 期：非 owner 只看 READY；本人可见全部状态（PENDING/PROCESSING/FAILED 由前端展示占位）
        if (MediaProcessAccessPolicy.shouldRestrictListToReady(viewer, owner.getId())) {
            wrapper.eq(Media::getProcessStatus, ProcessStatus.READY.name());
        }

        String type = query.getType() == null ? "ALL" : query.getType();
        if (!"ALL".equals(type)) {
            wrapper.eq(Media::getMediaType, MediaKind.valueOf(type).name());
        }
        String sort = query.getSort() == null ? "NEWEST" : query.getSort();
        if ("OLDEST".equals(sort)) {
            wrapper.orderByAsc(Media::getCreatedAt).orderByAsc(Media::getId);
        } else {
            wrapper.orderByDesc(Media::getCreatedAt).orderByDesc(Media::getId);
        }

        int pageNum = query.getPage() == null ? 1 : query.getPage();
        int pageSize = query.getSize() == null ? 12 : query.getSize();
        Page<Media> result = mediaMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);

        MediaOwnerVO ownerVO = userAssembler.toOwnerVO(owner);
        List<MediaVO> items = result.getRecords().stream()
                .map(media -> userAssembler.toMediaVO(media, ownerVO))
                .toList();
        return new PageResult<>(items, pageNum, pageSize, result.getTotal(), Math.max(0, result.getPages()));
    }

    // ------------------------------------------------------------------ 上传

    /**
     * 单文件上传：字段业务校验 → 统一文件校验（扩展名/声明 MIME/魔数/大小）→ 落盘 → 入库。
     * 入库失败会清理已落盘文件；user_id 强制取当前登录者，绝不接收请求体里的 user_id。
     */
    public MediaVO upload(LoginUser current, MultipartFile file, String visibilityRaw,
                          String titleRaw, String descriptionRaw) {
        FieldErrorCollector errors = new FieldErrorCollector();

        Visibility visibility = null;
        if (visibilityRaw == null || visibilityRaw.isBlank()) {
            errors.add("visibility", "可见范围不能为空（PUBLIC / FRIENDS / PRIVATE）");
        } else {
            try {
                visibility = Visibility.valueOf(visibilityRaw);
            } catch (IllegalArgumentException ex) {
                errors.add("visibility", "可见范围只能是 PUBLIC、FRIENDS 或 PRIVATE");
            }
        }

        String title = null;
        if (titleRaw != null && !titleRaw.isBlank()) {
            title = titleRaw.strip();
            int titleLength = TextUtils.length(title);
            if (titleLength < 1 || titleLength > 100) {
                errors.add("title", "标题长度需为 1-100 个字符");
            }
        }

        String description = descriptionRaw == null ? "" : descriptionRaw;
        if (TextUtils.length(description) > 500) {
            errors.add("description", "描述长度不能超过 500 个字符");
        }
        errors.throwIfAny();

        FileValidator.ValidatedFile validated = fileValidator.validate(file);
        if (title == null) {
            // 上传未填标题：取原文件名去扩展名并截断到 100 字符
            title = FileNameUtils.titleFromOriginalName(validated.originalName());
        }

        User user = userService.requireCurrentUser(current);
        String storageKey = fileStorageService.newMediaKey(user.getId(), validated.extension());
        fileStorageService.store(file, storageKey);

        LocalDateTime now = TimeUtils.now();
        Media media = new Media();
        media.setUserId(user.getId());
        media.setTitle(title);
        media.setDescription(description);
        media.setMediaType(validated.mediaKind());
        media.setOriginalName(validated.originalName());
        media.setStorageKey(storageKey);
        media.setMimeType(validated.mimeType());
        media.setFileSize(validated.size());
        media.setVisibility(visibility);
        boolean processingEnabled = appProperties.media().processingEnabled();
        media.setProcessStatus(processingEnabled ? ProcessStatus.PENDING : ProcessStatus.READY);
        media.setOriginalSize(validated.size());
        media.setProcessedAt(processingEnabled ? null : now);
        media.setCreatedAt(now);
        media.setUpdatedAt(now);

        try {
            mediaMapper.insert(media);
        } catch (RuntimeException ex) {
            // 数据库写入失败：清理磁盘文件，避免孤儿文件
            fileStorageService.deleteQuietly(storageKey);
            log.error("素材入库失败，已清理落盘文件 userId={} storageKey={}", user.getId(), storageKey, ex);
            if (ex instanceof BusinessException businessException) {
                throw businessException;
            }
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "素材保存失败，请稍后重试");
        }
        systemMonitorService.invalidateUploadsUsageCache();

        log.info("素材上传成功 id={} userId={} type={} size={} visibility={} processStatus={}", media.getId(),
                user.getId(), media.getMediaType(), media.getFileSize(), media.getVisibility(),
                media.getProcessStatus());
        return userAssembler.toMediaVO(media, userAssembler.toOwnerVO(user));
    }

    // ------------------------------------------------------------------ 预览 / 下载前的统一鉴权 + 文件定位

    /**
     * 主文件（download 始终用；旧素材的 stream 也用）：先 assertCanView + 状态判定，再定位 storage_key 文件。
     * 权限/状态失败时不会打开或输出任何文件字节。
     */
    public MediaContent openContent(LoginUser viewer, Long id) {
        return openContent(viewer, id, false);
    }

    /**
     * 第 4b 期：默认播放流（stream 用）——有 playback_key 用播放版（720p 流畅版；复用 main 时即 storage_key），
     * 否则回退 main（图片/旧视频/播放版 best-effort 失败）。mime 仍取 media.mimeType（新视频 video/mp4）。
     */
    public MediaContent openPlaybackContent(LoginUser viewer, Long id) {
        return openContent(viewer, id, true);
    }

    private MediaContent openContent(LoginUser viewer, Long id, boolean playback) {
        Media media = mediaMapper.selectById(id);
        assertContentReadable(viewer, media);

        String key = playback && media.getPlaybackKey() != null && !media.getPlaybackKey().isBlank()
                ? media.getPlaybackKey() : media.getStorageKey();
        Path path = fileStorageService.resolveExisting(key);
        if (path == null) {
            log.warn("素材元数据存在但磁盘文件缺失 mediaId={} playback={}", media.getId(), playback);
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "素材文件不存在");
        }
        long size;
        try {
            size = Files.size(path);
        } catch (IOException ex) {
            log.warn("读取素材文件大小失败 mediaId={}: {}", media.getId(), ex.toString());
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "素材文件不存在");
        }
        if (size < 0) {
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "素材文件不存在");
        }
        return new MediaContent(media, path, size);
    }

    /**
     * 第 4b 期：封面读取（cover 端点用）。先通过可见性 + 状态判定（非 READY：非 owner 40402；owner/admin 40930/40931），
     * 再要求 cover_key 非空且文件存在，否则 40404（无封面/封面损坏都按 40404）。
     */
    public CoverContent openCover(LoginUser viewer, Long id) {
        Media media = mediaMapper.selectById(id);
        assertContentReadable(viewer, media);
        String coverKey = media.getCoverKey();
        if (coverKey == null || coverKey.isBlank()) {
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "封面不存在");
        }
        Path path = fileStorageService.resolveExisting(coverKey);
        if (path == null) {
            log.warn("素材有封面元数据但磁盘封面缺失 mediaId={}", media.getId());
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "封面不存在");
        }
        long size;
        try {
            size = Files.size(path);
        } catch (IOException ex) {
            log.warn("读取封面文件大小失败 mediaId={}: {}", media.getId(), ex.toString());
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "封面不存在");
        }
        if (size < 0) {
            throw new BusinessException(ErrorCode.STORED_FILE_NOT_FOUND, "封面不存在");
        }
        String mime = media.getCoverMime() == null || media.getCoverMime().isBlank()
                ? "image/jpeg" : media.getCoverMime().trim();
        return new CoverContent(media, path, size, mime);
    }

    // ------------------------------------------------------------------ 编辑元数据 / 可见范围

    /**
     * PATCH：三个字段全部必填；仅上传者本人（assertCanManage），管理员不可改；
     * 标题去空白后 1-100 字符；描述 ≤500；可见范围三选一；权限变更立即生效。
     */
    public MediaVO updateMedia(LoginUser current, Long id, UpdateMediaRequest request) {
        Media media = mediaMapper.selectById(id);
        mediaPermissionService.assertCanManage(current, media);

        FieldErrorCollector errors = new FieldErrorCollector();

        String title = request.getTitle() == null ? null : request.getTitle().strip();
        if (title == null || TextUtils.length(title) < 1 || TextUtils.length(title) > 100) {
            errors.add("title", "标题需为 1-100 个字符");
        }

        String description = request.getDescription();
        if (description == null) {
            errors.add("description", "描述不能为空（可为空字符串）");
        } else if (TextUtils.length(description) > 500) {
            errors.add("description", "描述长度不能超过 500 个字符");
        }

        Visibility visibility = null;
        if (request.getVisibility() == null) {
            errors.add("visibility", "可见范围不能为空");
        } else {
            try {
                visibility = Visibility.valueOf(request.getVisibility());
            } catch (IllegalArgumentException ex) {
                errors.add("visibility", "可见范围只能是 PUBLIC、FRIENDS 或 PRIVATE");
            }
        }
        errors.throwIfAny();

        LocalDateTime now = TimeUtils.now();
        int rows = mediaMapper.update(null, new LambdaUpdateWrapper<Media>()
                .eq(Media::getId, media.getId())
                .eq(Media::getUserId, current.id())
                .set(Media::getTitle, title)
                .set(Media::getDescription, description)
                .set(Media::getVisibility, visibility.name())
                .set(Media::getUpdatedAt, now));
        if (rows != 1) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND);
        }

        Media updated = mediaMapper.selectById(media.getId());
        if (updated == null) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND);
        }
        return toVO(updated);
    }

    // ------------------------------------------------------------------ 删除

    /**
     * 删除：assertCanManage → 物理删除 DB 行 → 删除磁盘文件（文件删除失败只记日志，不回滚 DB）。
     */
    public MediaDeleteResponse deleteMedia(LoginUser current, Long id) {
        Media media = mediaMapper.selectById(id);
        mediaPermissionService.assertCanManage(current, media);

        int rows = mediaMapper.deleteById(media.getId());
        if (rows == 0) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND);
        }
        // 第 4b 期：清理 main + playback（仅当不同于 main）+ cover；有序去重，避免重复删除
        for (String key : MediaArtifactKeys.cleanupKeys(media)) {
            fileStorageService.deleteQuietly(key);
        }
        systemMonitorService.invalidateUploadsUsageCache();
        log.info("素材删除成功 id={} userId={}", media.getId(), media.getUserId());
        return new MediaDeleteResponse(media.getId());
    }

    // ------------------------------------------------------------------ internals

    /**
     * 详情 / stream / download 的统一读取判定：先做可见性鉴权（40402/40100/40301），
     * 再做第 4 期处理状态判定（非 owner/admin 非 READY → 40402；owner/admin → 40930/40931）。
     */
    private void assertContentReadable(LoginUser viewer, Media media) {
        mediaPermissionService.assertCanView(viewer, media);
        MediaProcessAccessPolicy.assertReadable(viewer, media);
    }

    private MediaVO toVO(Media media) {
        User owner = userMapper.selectById(media.getUserId());
        if (owner == null) {
            throw new BusinessException(ErrorCode.MEDIA_NOT_FOUND);
        }
        return userAssembler.toMediaVO(media, owner);
    }
}
