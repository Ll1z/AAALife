package com.aaalife.common;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/**
 * 时间工具：全项目统一使用 Asia/Shanghai；写库时间截断到秒（MySQL DATETIME 无小数秒）。
 */
public final class TimeUtils {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter DISPLAY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private TimeUtils() {
    }

    /** 当前时间（截断到秒），用于写库与计算业务时间。 */
    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.SECONDS);
    }

    /** 带毫秒的当前时间，仅用于计算剩余冷却时间。 */
    public static LocalDateTime nowPrecise() {
        return LocalDateTime.now(ZONE);
    }

    public static String format(LocalDateTime time) {
        return time == null ? null : DISPLAY_FORMATTER.format(time);
    }
}
