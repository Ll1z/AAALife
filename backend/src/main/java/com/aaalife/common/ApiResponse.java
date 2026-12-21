package com.aaalife.common;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * 统一响应体：{ code, message, data }。成功 code=0、message="ok"。
 */
@JsonPropertyOrder({"code", "message", "data"})
public record ApiResponse<T>(int code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "ok", null);
    }

    public static ApiResponse<Object> error(ErrorCode errorCode, String message, Object data) {
        return new ApiResponse<>(errorCode.getCode(),
                message == null || message.isBlank() ? errorCode.getDefaultMessage() : message, data);
    }
}
