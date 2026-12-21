package com.aaalife.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.List;

/**
 * CORS：CORS_ALLOWED_ORIGINS 逗号分隔，允许携带 Cookie（credentials）。
 *
 * <p>用 Filter（最高优先级）而不是 MVC addCorsMappings，是为了让过滤器层直接写出的
 * 401/403 JSON 也带 CORS 头；Vite 代理同源场景同样兼容。</p>
 */
@Configuration
@RequiredArgsConstructor
public class CorsConfig {

    private final AppProperties appProperties;

    @Bean
    public FilterRegistrationBean<CorsFilter> aaalifeCorsFilterRegistration() {
        List<String> origins = appProperties.cors().allowedOrigins() == null ? List.of()
                : appProperties.cors().allowedOrigins().stream()
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .distinct()
                .toList();

        CorsConfiguration config = new CorsConfiguration();
        if (origins.contains("*")) {
            // allowCredentials=true 时不能用 allowedOrigins("*")，用 originPatterns 合法回显
            config.setAllowedOriginPatterns(List.of("*"));
        } else {
            config.setAllowedOrigins(origins);
        }
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("Content-Disposition", "Content-Range", "Content-Length",
                "Accept-Ranges", "Retry-After"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);

        FilterRegistrationBean<CorsFilter> registration = new FilterRegistrationBean<>(new CorsFilter(source));
        registration.setName("aaalifeCorsFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
