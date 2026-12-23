package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.MultipartUtils;
import com.aaalife.dto.media.MediaDeleteResponse;
import com.aaalife.dto.media.MediaVO;
import com.aaalife.dto.media.UpdateMediaRequest;
import com.aaalife.security.AuthContext;
import com.aaalife.security.LoginUser;
import com.aaalife.security.PublicApi;
import com.aaalife.security.UserApi;
import com.aaalife.service.MediaService;
import com.aaalife.service.MediaStreamWriter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 素材接口（/api/media）：上传、详情、stream（Range）、download、PATCH、DELETE。
 * 权限全部由 MediaService → MediaPermissionService 统一判定，Controller 不做可见性判断。
 */
@RestController
@RequestMapping("/api/media")
@RequiredArgsConstructor
public class MediaController {

    private final MediaService mediaService;
    private final MediaStreamWriter mediaStreamWriter;

    @UserApi
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<MediaVO> upload(@RequestParam("file") MultipartFile file,
                                       @RequestParam(value = "visibility", required = false) String visibility,
                                       @RequestParam(value = "title", required = false) String title,
                                       @RequestParam(value = "description", required = false) String description,
                                       HttpServletRequest request) {
        MultipartUtils.requireSingleFilePart(request, "file");
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(mediaService.upload(current, file, visibility, title, description));
    }

    @PublicApi
    @GetMapping("/{id}")
    public ApiResponse<MediaVO> detail(@PathVariable Long id, HttpServletRequest request) {
        return ApiResponse.ok(mediaService.getDetail(AuthContext.getCurrentUser(request), id));
    }

    @PublicApi
    @GetMapping("/{id}/stream")
    public void stream(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        // 第 4b 期：stream 走默认播放流（有 playback_key 用 720p 流畅版，否则 main）；旧素材/图片仍 main
        MediaService.MediaContent content = mediaService.openPlaybackContent(AuthContext.getCurrentUser(request), id);
        mediaStreamWriter.writeStream(request, response, content);
    }

    @PublicApi
    @GetMapping("/{id}/download")
    public void download(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        // 第 4b 期：download 始终 main（1080p/合规原画质主文件）
        MediaService.MediaContent content = mediaService.openContent(AuthContext.getCurrentUser(request), id);
        mediaStreamWriter.writeDownload(response, content);
    }

    /**
     * 第 4b 期：封面（独立 JPEG）。权限/状态与 detail/stream 相同（非 READY：非 owner 40402，owner 40930/40931）；
     * 无封面 → 40404。普通端 Cache-Control: private, no-cache；不支持 Range。
     */
    @PublicApi
    @GetMapping("/{id}/cover")
    public void cover(@PathVariable Long id, HttpServletRequest request, HttpServletResponse response) {
        MediaService.CoverContent cover = mediaService.openCover(AuthContext.getCurrentUser(request), id);
        mediaStreamWriter.writeCover(response, cover, "private, no-cache");
    }

    @UserApi
    @PatchMapping("/{id}")
    public ApiResponse<MediaVO> update(@PathVariable Long id, @Valid @RequestBody UpdateMediaRequest body,
                                       HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(mediaService.updateMedia(current, id, body));
    }

    @UserApi
    @DeleteMapping("/{id}")
    public ApiResponse<MediaDeleteResponse> delete(@PathVariable Long id, HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(mediaService.deleteMedia(current, id));
    }
}
