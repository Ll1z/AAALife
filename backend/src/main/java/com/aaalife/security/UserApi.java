package com.aaalife.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 普通用户接口：需要登录且角色必须为 USER；管理员 Token 访问返回 40300。
 * （未标注 @PublicApi / @AdminApi 的接口默认同样要求普通用户登录，本注解为显式契约标注。）
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface UserApi {
}
