package com.aaalife.common;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/** multipart 请求辅助校验。 */
public final class MultipartUtils {

    private MultipartUtils() {
    }

    /** 单文件接口只允许一个 file part；多文件必须由前端逐个调用（本后端不提供多文件单请求接口）。 */
    public static void requireSingleFilePart(HttpServletRequest request, String fieldName) {
        if (request instanceof MultipartHttpServletRequest multipartRequest
                && multipartRequest.getFiles(fieldName).size() > 1) {
            throw BusinessException.validation(fieldName, "一次只能上传一个文件");
        }
    }
}
