package com.aaalife.common;

import com.fasterxml.jackson.databind.JsonMappingException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 全局异常处理器：所有失败响应都转换为 { code, message, data }，
 * 不向客户端暴露堆栈、SQL、磁盘路径等实现细节。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // ------------------------------------------------------------------ 业务异常

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Object>> handleBusiness(BusinessException ex, HttpServletRequest request) {
        ErrorCode code = ex.getErrorCode();
        if (code.getHttpStatus() >= 500) {
            log.error("业务处理失败 {} {} -> code={}", request.getMethod(), request.getRequestURI(), code.getCode(), ex);
        } else {
            log.debug("业务拒绝 {} {} -> code={} message={}", request.getMethod(), request.getRequestURI(),
                    code.getCode(), ex.getMessage());
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(code.getHttpStatus());
        // 42900（验证码冷却）与 42920（管理员登录限流锁定）都带 data.retryAfterSeconds + Retry-After
        if (code.getHttpStatus() == 429 && ex.getData() instanceof Map<?, ?> data
                && data.get("retryAfterSeconds") instanceof Number retryAfter) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, retryAfter.longValue())));
        }
        return builder.body(ApiResponse.error(code, ex.getMessage(), ex.getData()));
    }

    // ------------------------------------------------------------------ 参数校验

    /** @Valid @RequestBody 与 @Valid @ModelAttribute 的校验失败（MethodArgumentNotValidException 是 BindException 子类） */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<ApiResponse<Object>> handleBind(BindException ex) {
        return validationResponse(fieldErrors(ex.getBindingResult()));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Object>> handleConstraintViolation(ConstraintViolationException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            String path = violation.getPropertyPath().toString();
            String field = path.contains(".") ? path.substring(path.lastIndexOf('.') + 1) : path;
            errors.putIfAbsent(field, violation.getMessage());
        }
        return validationResponse(errors);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodValidation(HandlerMethodValidationException ex) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getAllValidationResults().forEach(result -> {
            String field = result.getMethodParameter().getParameterName();
            result.getResolvableErrors().forEach(error -> errors.putIfAbsent(
                    field == null ? "request" : field,
                    error.getDefaultMessage() == null ? "参数不合法" : error.getDefaultMessage()));
        });
        return validationResponse(errors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Object>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return validationResponse(Map.of(ex.getName(), "参数格式不正确"));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Object>> handleMissingParam(MissingServletRequestParameterException ex) {
        String name = ex.getParameterName();
        return validationResponse(Map.of(name,
                "file".equals(name) ? "请选择要上传的文件" : "缺少必填参数 " + name));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Object>> handleMissingPart(MissingServletRequestPartException ex) {
        String name = ex.getRequestPartName();
        return validationResponse(Map.of(name,
                "file".equals(name) ? "请选择要上传的文件" : "缺少必填参数 " + name));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Object>> handleUnreadable(HttpMessageNotReadableException ex) {
        Throwable cause = ex.getCause();
        while (cause != null && !(cause instanceof JsonMappingException)) {
            cause = cause.getCause();
        }
        if (cause instanceof JsonMappingException mappingException) {
            String field = mappingException.getPath().stream()
                    .map(JsonMappingException.Reference::getFieldName)
                    .filter(name -> name != null && !name.isBlank())
                    .collect(Collectors.joining("."));
            if (!field.isEmpty()) {
                return validationResponse(Map.of(field, "字段格式不正确"));
            }
        }
        // 请求体不是合法 JSON / 缺少请求体：40000，不回显解析器内部信息
        return ResponseEntity.badRequest().body(
                ApiResponse.error(ErrorCode.BAD_REQUEST, "请求体格式错误", null));
    }

    // ------------------------------------------------------------------ 协议级错误

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMediaType(HttpMediaTypeNotSupportedException ex) {
        return ResponseEntity.status(ErrorCode.FILE_TYPE_UNSUPPORTED.getHttpStatus()).body(
                ApiResponse.error(ErrorCode.FILE_TYPE_UNSUPPORTED, "不支持的请求 Content-Type", null));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(ErrorCode.METHOD_NOT_ALLOWED.getHttpStatus()).body(
                ApiResponse.error(ErrorCode.METHOD_NOT_ALLOWED, null, null));
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResponse<Object>> handleNotFound(Exception ex) {
        return ResponseEntity.status(ErrorCode.API_NOT_FOUND.getHttpStatus()).body(
                ApiResponse.error(ErrorCode.API_NOT_FOUND, null, null));
    }

    @ExceptionHandler(RangeNotSatisfiableException.class)
    public ResponseEntity<ApiResponse<Object>> handleRangeNotSatisfiable(RangeNotSatisfiableException ex) {
        return ResponseEntity.status(ErrorCode.RANGE_NOT_SATISFIABLE.getHttpStatus())
                .header(HttpHeaders.CONTENT_RANGE, "bytes */" + ex.getFileSize())
                .body(ApiResponse.error(ErrorCode.RANGE_NOT_SATISFIABLE, null, null));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Object>> handleMaxUpload(MaxUploadSizeExceededException ex) {
        log.warn("上传请求超过容器限制: {}", ex.getMessage());
        return ResponseEntity.status(ErrorCode.FILE_TOO_LARGE.getHttpStatus()).body(
                ApiResponse.error(ErrorCode.FILE_TOO_LARGE, null, null));
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiResponse<Object>> handleMultipart(MultipartException ex) {
        if (isSizeExceeded(ex)) {
            log.warn("multipart 大小超限: {}", ex.getMessage());
            return ResponseEntity.status(ErrorCode.FILE_TOO_LARGE.getHttpStatus()).body(
                    ApiResponse.error(ErrorCode.FILE_TOO_LARGE, null, null));
        }
        log.warn("multipart 请求解析失败: {}", ex.getMessage());
        return ResponseEntity.badRequest().body(
                ApiResponse.error(ErrorCode.BAD_REQUEST, "multipart 请求解析失败", null));
    }

    // ------------------------------------------------------------------ 兜底

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleUnknown(Exception ex, HttpServletRequest request,
                                                             HttpServletResponse response) {
        if (response.isCommitted()) {
            // 流式响应已经开始写出（例如客户端中途断开），无法再改写 JSON
            log.warn("响应已提交后发生异常 {} {}: {}", request.getMethod(), request.getRequestURI(),
                    ex.getClass().getSimpleName());
            return null;
        }
        log.error("未处理异常 {} {}", request.getMethod(), request.getRequestURI(), ex);
        return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.getHttpStatus()).body(
                ApiResponse.error(ErrorCode.INTERNAL_ERROR, null, null));
    }

    // ------------------------------------------------------------------ helpers

    private ResponseEntity<ApiResponse<Object>> validationResponse(Map<String, String> fieldErrors) {
        return ResponseEntity.badRequest().body(
                ApiResponse.error(ErrorCode.VALIDATION_FAILED, ErrorCode.VALIDATION_FAILED.getDefaultMessage(),
                        Map.of("fieldErrors", fieldErrors)));
    }

    private Map<String, String> fieldErrors(BindingResult bindingResult) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError fieldError : bindingResult.getFieldErrors()) {
            String message = fieldError.isBindingFailure()
                    ? "参数格式不正确"
                    : (fieldError.getDefaultMessage() == null ? "参数不合法" : fieldError.getDefaultMessage());
            errors.putIfAbsent(fieldError.getField(), message);
        }
        for (ObjectError objectError : bindingResult.getGlobalErrors()) {
            errors.putIfAbsent("_global",
                    objectError.getDefaultMessage() == null ? "参数不合法" : objectError.getDefaultMessage());
        }
        return errors;
    }

    private boolean isSizeExceeded(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            String name = current.getClass().getSimpleName();
            if (name.contains("SizeLimitExceeded") || name.contains("SizeException")
                    || current instanceof MaxUploadSizeExceededException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
