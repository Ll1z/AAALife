package com.aaalife.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 公开接口：允许游客访问；可携带可选登录态（有效 Access Token 会被解析为当前用户）。
 * 若携带过期/无效 Access Token，仍返回 401（/api/auth/** 公开端点除外）。
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface PublicApi {
}
