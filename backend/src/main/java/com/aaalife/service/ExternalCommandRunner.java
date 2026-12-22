package com.aaalife.service;

import com.aaalife.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 外部命令执行器（ffmpeg / ffprobe / ImageMagick convert / identify）：
 * - ProcessBuilder 参数列表，无 shell；stdout/stderr 重定向到处理临时目录下的文件，避免管道写满死锁；
 * - 超时强制终止（图片默认 120s / 视频默认 43200s，防卡死）；关闭 stdin；
 * - 返回 stdout（供 ffprobe/identify 解析）与 stderr 尾部（仅用于日志，不写 process_error）；
 * - 线程被中断（应用关闭/重启）时强杀子进程并抛出 ProcessingInterruptedException，不标记失败；
 * - 临时文件在 finally 中清理；文件名统一以 banmu-cmd- 开头，便于启动清理识别。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExternalCommandRunner {

    private static final int STDERR_TAIL_BYTES = 8192;
    private static final long MAX_STDOUT_BYTES = 4L * 1024 * 1024;

    private final AppProperties appProperties;

    public record Result(int exitCode, String stdout, String stderrTail, boolean timedOut, long durationMs) {
    }

    /**
     * 执行命令并等待完成（含超时）。
     *
     * @throws MediaProcessException                     启动失败/IO 错误（用户安全文案）
     * @throws MediaProcessException.ProcessingInterruptedException 线程被中断
     */
    public Result run(List<String> command, long timeoutSeconds, String label) {
        Path tmpDir = Path.of(appProperties.media().processTmpDir()).toAbsolutePath().normalize();
        Path stdoutFile = null;
        Path stderrFile = null;
        Process process = null;
        long startedNanos = System.nanoTime();
        try {
            Files.createDirectories(tmpDir);
            String safeLabel = label == null ? "cmd" : label.replaceAll("[^A-Za-z0-9_-]", "-");
            stdoutFile = Files.createTempFile(tmpDir, "banmu-cmd-" + safeLabel + "-", ".out");
            stderrFile = Files.createTempFile(tmpDir, "banmu-cmd-" + safeLabel + "-", ".err");
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectOutput(stdoutFile.toFile());
            builder.redirectError(stderrFile.toFile());
            try {
                process = builder.start();
            } catch (IOException ex) {
                throw new MediaProcessException("素材处理组件暂不可用，请稍后重试", "start:" + safeLabel,
                        "无法启动命令 " + command.get(0) + ": " + ex.getMessage());
            }
            // 关闭 stdin：ffmpeg 已带 -nostdin；这里再保证任何工具都不会因等待输入挂起
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // 子进程可能已退出
            }
            boolean finished;
            try {
                finished = process.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                process.destroyForcibly();
                waitQuietly(process, 5);
                Thread.currentThread().interrupt();
                throw new MediaProcessException.ProcessingInterruptedException("命令被中断: " + safeLabel, ex);
            }
            boolean timedOut = false;
            if (!finished) {
                timedOut = true;
                process.destroyForcibly();
                waitQuietly(process, 10);
            }
            int exitCode = timedOut ? -1 : process.exitValue();
            String stdout = readHead(stdoutFile, MAX_STDOUT_BYTES);
            String stderrTail = readTail(stderrFile, STDERR_TAIL_BYTES);
            long durationMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            return new Result(exitCode, stdout, stderrTail, timedOut, durationMs);
        } catch (IOException ex) {
            throw new MediaProcessException("素材处理组件暂不可用，请稍后重试", "io:" + label,
                    "命令执行 I/O 失败: " + ex.getMessage());
        } finally {
            deleteQuietly(stdoutFile);
            deleteQuietly(stderrFile);
        }
    }

    private void waitQuietly(Process process, int seconds) {
        try {
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) {
                log.warn("外部处理进程在强杀后仍未退出 pid={}", process.pid());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private String readHead(Path file, long maxBytes) {
        if (file == null) {
            return "";
        }
        try {
            if (!Files.isRegularFile(file)) {
                return "";
            }
            try (InputStream input = Files.newInputStream(file)) {
                return new String(input.readNBytes((int) Math.min(maxBytes, Integer.MAX_VALUE)), StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            return "";
        }
    }

    private String readTail(Path file, int maxBytes) {
        if (file == null) {
            return "";
        }
        try {
            long size = Files.size(file);
            if (size <= 0) {
                return "";
            }
            int length = (int) Math.min(size, maxBytes);
            byte[] buffer = new byte[length];
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
                channel.position(size - length);
                ByteBuffer byteBuffer = ByteBuffer.wrap(buffer);
                while (byteBuffer.hasRemaining()) {
                    if (channel.read(byteBuffer) < 0) {
                        break;
                    }
                }
                return new String(buffer, 0, byteBuffer.position(), StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            return "";
        }
    }

    private void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时文件清理失败不影响主流程
        }
    }
}
