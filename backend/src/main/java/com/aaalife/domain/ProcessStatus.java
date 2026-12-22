package com.aaalife.domain;

/**
 * 第 4 期媒体处理状态机（media.process_status）：
 * PENDING → PROCESSING → READY / FAILED。
 * 上传后为 PENDING（legacy 兼容模式直接 READY）；worker 认领后 PROCESSING；
 * 成功 READY（可访问），失败 FAILED（原文件已删除，保留 DB 行供 owner/admin 查看/删除）。
 */
public enum ProcessStatus {
    PENDING,
    PROCESSING,
    READY,
    FAILED
}
