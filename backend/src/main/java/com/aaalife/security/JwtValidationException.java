package com.aaalife.security;

import lombok.Getter;

/** JWT 校验失败：区分“已过期”和“无效/被篡改/类型不符”，便于映射 40101/40102 或 40103。 */
@Getter
public class JwtValidationException extends RuntimeException {

    public enum Reason {
        EXPIRED,
        INVALID
    }

    private final Reason reason;

    public JwtValidationException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }
}
