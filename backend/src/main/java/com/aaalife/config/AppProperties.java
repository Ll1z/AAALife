package com.aaalife.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 应用配置（application.yml 中 app.* 前缀；值来自仓库根 .env 或真实环境变量）。
 * 不包含任何敏感信息的默认值；JWT 密钥仅从 JWT_SECRET 读取。
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Cookie cookie,
        Cors cors,
        Upload upload,
        Email email,
        Admin admin
) {
    public record Jwt(String secret, long accessTtlSeconds, long refreshTtlSeconds) {
    }

    public record Cookie(boolean secure) {
    }

    public record Cors(List<String> allowedOrigins) {
    }

    public record Upload(String dir, long imageMaxBytes, long videoMaxBytes, int maxBatchCount,
                         String multipartTempDir) {
    }

    public record Email(boolean smtpEnabled, String from, long codeTtlSeconds, long codeCooldownSeconds,
                        int codeMaxAttempts) {
    }

    public record Admin(String username, String password, String nickname, String email) {
    }
}
