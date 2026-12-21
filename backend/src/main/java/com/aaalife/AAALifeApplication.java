package com.aaalife;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.util.TimeZone;

/**
 * AAALife 第 1 期后端启动类。
 *
 * <p>所有业务时间统一按 Asia/Shanghai 处理（数据库 DATETIME 不存时区，
 * JDBC URL 的 serverTimezone=Asia/Shanghai 与 JVM 默认时区保持一致）。</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@MapperScan("com.aaalife.mapper")
public class AAALifeApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        SpringApplication.run(AAALifeApplication.class, args);
    }
}
