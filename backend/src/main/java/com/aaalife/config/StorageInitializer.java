package com.aaalife.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 启动时确保上传目录、multipart 临时目录存在。
 * multipart 临时目录放 F 盘（MULTIPART_TEMP_DIR），避免大文件写满 C 盘 java.io.tmpdir。
 */
@Slf4j
@Component
public class StorageInitializer implements InitializingBean {

    private final AppProperties appProperties;
    private final String multipartLocation;

    public StorageInitializer(AppProperties appProperties,
                              @Value("${spring.servlet.multipart.location:}") String multipartLocation) {
        this.appProperties = appProperties;
        this.multipartLocation = multipartLocation;
    }

    @Override
    public void afterPropertiesSet() throws IOException {
        Path uploadRoot = Path.of(appProperties.upload().dir()).toAbsolutePath().normalize();
        Path tempDir = Path.of(multipartLocation.isBlank()
                ? appProperties.upload().multipartTempDir() : multipartLocation).toAbsolutePath().normalize();
        Files.createDirectories(uploadRoot);
        Files.createDirectories(tempDir);
        if (!Files.isWritable(uploadRoot) || !Files.isWritable(tempDir)) {
            throw new IllegalStateException("上传目录或 multipart 临时目录不可写: " + uploadRoot + " / " + tempDir);
        }
        log.info("存储目录已就绪 uploadDir={} multipartTempDir={}", uploadRoot, tempDir);
    }
}
