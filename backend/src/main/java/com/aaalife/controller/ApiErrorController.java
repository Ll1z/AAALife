package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.ErrorCode;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 接管容器级 /error 转发，保证任何错误都返回统一 JSON，不输出 Whitelabel/堆栈/路径。
 */
@RestController
public class ApiErrorController implements ErrorController {

    @RequestMapping("/error")
    public ResponseEntity<ApiResponse<Object>> handleError(HttpServletRequest request) {
        Object statusAttr = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = statusAttr instanceof Integer value ? value : 500;
        ErrorCode code = switch (status) {
            case 400 -> ErrorCode.BAD_REQUEST;
            case 401 -> ErrorCode.UNAUTHORIZED;
            case 403 -> ErrorCode.FORBIDDEN;
            case 404 -> ErrorCode.API_NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 413 -> ErrorCode.FILE_TOO_LARGE;
            case 415 -> ErrorCode.FILE_TYPE_UNSUPPORTED;
            case 429 -> ErrorCode.CODE_TOO_FREQUENT;
            default -> ErrorCode.INTERNAL_ERROR;
        };
        int finalStatus = status >= 400 && status <= 599 ? status : 500;
        if (code == ErrorCode.INTERNAL_ERROR) {
            finalStatus = 500;
        }
        return ResponseEntity.status(finalStatus).body(ApiResponse.error(code, null, null));
    }
}
