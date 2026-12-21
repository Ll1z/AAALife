package com.aaalife.common;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 统一业务错误码（与 docs/02 第 1.4 节一致）。
 *
 * <p>40403/40404/40405/40500/41600 是契约错误码表未覆盖场景的补充码：
 * 头像不存在、磁盘文件缺失、接口不存在、方法不支持、Range 不可满足。
 * 其余全部沿用文档定义的 code 与 HTTP 状态码。</p>
 */
@Getter
public enum ErrorCode {

    BAD_REQUEST(40000, 400, "请求参数错误"),
    VALIDATION_FAILED(40001, 400, "参数校验失败"),
    EMAIL_CODE_INVALID(40010, 400, "邮箱验证码错误或已过期"),
    OLD_PASSWORD_INCORRECT(40012, 400, "旧密码不正确"),

    UNAUTHORIZED(40100, 401, "请先登录"),
    ACCESS_TOKEN_EXPIRED(40101, 401, "登录已过期，请刷新登录状态"),
    ACCESS_TOKEN_INVALID(40102, 401, "登录凭证无效"),
    REFRESH_TOKEN_INVALID(40103, 401, "Refresh Token 无效或已过期"),
    LOGIN_FAILED(40110, 401, "用户名或密码错误"),

    FORBIDDEN(40300, 403, "无权限访问该接口"),
    MEDIA_FORBIDDEN(40301, 403, "无权访问该资源"),
    MEDIA_NOT_OWNED(40302, 403, "只能操作自己的素材"),
    ADMIN_LOGIN_FORBIDDEN(40310, 403, "管理员账号不能使用普通用户入口"),

    USER_NOT_FOUND(40401, 404, "用户不存在"),
    MEDIA_NOT_FOUND(40402, 404, "素材不存在"),
    AVATAR_NOT_FOUND(40403, 404, "头像不存在"),
    STORED_FILE_NOT_FOUND(40404, 404, "文件不存在"),
    API_NOT_FOUND(40405, 404, "接口不存在"),
    METHOD_NOT_ALLOWED(40500, 405, "请求方法不支持"),

    USERNAME_TAKEN(40900, 409, "用户名已被使用"),
    EMAIL_TAKEN(40901, 409, "邮箱已被注册"),

    FILE_TOO_LARGE(41300, 413, "文件大小超过限制"),
    FILE_TYPE_UNSUPPORTED(41500, 415, "文件类型不支持"),
    RANGE_NOT_SATISFIABLE(41600, 416, "请求的范围不合法"),
    CODE_TOO_FREQUENT(42900, 429, "验证码请求过于频繁"),

    INTERNAL_ERROR(50000, 500, "服务器内部错误");

    private final int code;
    private final int httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, int httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public HttpStatus resolveHttpStatus() {
        return HttpStatus.valueOf(httpStatus);
    }
}
