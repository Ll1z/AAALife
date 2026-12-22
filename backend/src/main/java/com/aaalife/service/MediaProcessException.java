package com.aaalife.service;

/**
 * 媒体处理失败：userMessage 是写入 process_error 的简短安全文案（≤255，不含 stderr/路径），
 * stage 为失败阶段（probe/convert/ffmpeg/identify/validate/replace 等），detail/stderrTail 只进日志。
 */
public class MediaProcessException extends RuntimeException {

    private final String userMessage;
    private final String stage;
    private final String stderrTail;

    public MediaProcessException(String userMessage, String stage, String detail, String stderrTail) {
        super(detail == null ? userMessage : detail);
        this.userMessage = userMessage;
        this.stage = stage;
        this.stderrTail = stderrTail;
    }

    public MediaProcessException(String userMessage, String stage, String detail) {
        this(userMessage, stage, detail, null);
    }

    public String getUserMessage() {
        return userMessage;
    }

    public String getStage() {
        return stage;
    }

    public String getStderrTail() {
        return stderrTail;
    }

    /** 处理线程被中断（应用关闭/重启）：不应把素材标记 FAILED；保留 PROCESSING 由启动恢复重置为 PENDING。 */
    public static class ProcessingInterruptedException extends RuntimeException {
        public ProcessingInterruptedException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
