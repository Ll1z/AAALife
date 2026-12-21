package com.aaalife.dto.media;

import java.util.List;

public record UploadRulesVO(
        List<String> imageExtensions,
        List<String> videoExtensions,
        long imageMaxBytes,
        long videoMaxBytes,
        int maxBatchCount,
        String accept
) {
}
