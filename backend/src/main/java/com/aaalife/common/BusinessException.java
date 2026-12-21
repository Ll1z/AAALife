package com.aaalife.common;

import lombok.Getter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可预期的业务异常：由全局异常处理器转换为统一错误响应，不向客户端暴露堆栈。
 */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final Object data;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, errorCode.getDefaultMessage(), null);
    }

    public BusinessException(ErrorCode errorCode, String message) {
        this(errorCode, message, null);
    }

    public BusinessException(ErrorCode errorCode, String message, Object data) {
        super(message);
        this.errorCode = errorCode;
        this.data = data;
    }

    /** 参数校验失败：data.fieldErrors = { field: message } */
    public static BusinessException validation(Map<String, String> fieldErrors) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, ErrorCode.VALIDATION_FAILED.getDefaultMessage(),
                Map.of("fieldErrors", new LinkedHashMap<>(fieldErrors)));
    }

    public static BusinessException validation(String field, String message) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        fieldErrors.put(field, message);
        return validation(fieldErrors);
    }

    /** 42900：data.retryAfterSeconds = 剩余冷却秒数 */
    public static BusinessException tooFrequent(int retryAfterSeconds) {
        return new BusinessException(ErrorCode.CODE_TOO_FREQUENT, ErrorCode.CODE_TOO_FREQUENT.getDefaultMessage(),
                Map.of("retryAfterSeconds", Math.max(1, retryAfterSeconds)));
    }
}
