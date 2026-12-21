package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.config.AppProperties;
import com.aaalife.dto.media.UploadRulesVO;
import com.aaalife.security.PublicApi;
import com.aaalife.service.FileValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 上传规则（公开）：按 .env 的 IMAGE_MAX_BYTES / VIDEO_MAX_BYTES / MAX_BATCH_COUNT 动态返回。
 */
@RestController
@RequestMapping("/api/meta")
@RequiredArgsConstructor
public class MetaController {

    private final AppProperties appProperties;

    @PublicApi
    @GetMapping("/upload-rules")
    public ApiResponse<UploadRulesVO> uploadRules() {
        AppProperties.Upload upload = appProperties.upload();
        return ApiResponse.ok(new UploadRulesVO(
                FileValidator.IMAGE_EXTENSIONS,
                FileValidator.VIDEO_EXTENSIONS,
                upload.imageMaxBytes(),
                upload.videoMaxBytes(),
                upload.maxBatchCount(),
                FileValidator.ACCEPT
        ));
    }
}
