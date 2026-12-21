package com.aaalife.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 启动完成后打印生效配置摘要（不含任何密钥/密码），便于确认 .env 已被正确加载。
 */
@Slf4j
@Component
@Order(20)
@RequiredArgsConstructor
public class StartupReporter implements ApplicationRunner {

    private final AppProperties appProperties;
    private final Environment environment;

    @Override
    public void run(ApplicationArguments args) {
        AppProperties.Upload upload = appProperties.upload();
        log.info("AAALife 后端启动完成 | port={} | dbUrl={} | uploadDir={} | multipartTempDir={} | "
                        + "imageMaxBytes={} | videoMaxBytes={} | maxBatchCount={} | smtpEnabled={} | "
                        + "cookieSecure={} | accessTtlSeconds={} | refreshTtlSeconds={} | corsOrigins={} | logFile={}",
                environment.getProperty("server.port"),
                environment.getProperty("spring.datasource.url"),
                Path.of(upload.dir()).toAbsolutePath().normalize(),
                upload.multipartTempDir(),
                upload.imageMaxBytes(),
                upload.videoMaxBytes(),
                upload.maxBatchCount(),
                appProperties.email().smtpEnabled(),
                appProperties.cookie().secure(),
                appProperties.jwt().accessTtlSeconds(),
                appProperties.jwt().refreshTtlSeconds(),
                appProperties.cors().allowedOrigins(),
                environment.getProperty("logging.file.name", "(console only)"));
    }
}
