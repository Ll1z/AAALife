package com.aaalife.config;

import com.aaalife.mapper.UserMapper;
import com.aaalife.security.AuthCookieService;
import com.aaalife.security.AuthInterceptor;
import com.aaalife.security.JwtAuthenticationFilter;
import com.aaalife.security.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 层装配：JWT 过滤器（单次注册、固定顺序）+ 授权拦截器。
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final JwtService jwtService;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;
    private final AuthCookieService authCookieService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor).addPathPatterns("/api/**");
    }

    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterRegistration() {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userMapper, objectMapper,
                authCookieService);
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setName("jwtAuthenticationFilter");
        registration.addUrlPatterns("/*");
        // 必须排在 CorsFilter（HIGHEST_PRECEDENCE）之后，保证 401/403 响应也带 CORS 头
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
