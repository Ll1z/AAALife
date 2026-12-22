package com.aaalife.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 第 4 期定时任务线程池：
 * - 图片轮询、视频轮询、告警检查各占一个调度线程（互不阻塞），池大小 4 留余量；
 * - 图片与视频各自只有一个重复任务（fixedDelay 串行），因此单类型单并发、总并发 2；
 *   长视频转码只占用视频线程，不会堵住图片处理。
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {

    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("banmu-scheduler-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setAwaitTerminationSeconds(10);
        scheduler.initialize();
        return scheduler;
    }
}
