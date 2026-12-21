package com.aaalife.common;

import lombok.Getter;

/** Range 请求无法满足（416）：由全局异常处理器带 Content-Range: bytes * /size 返回 JSON 错误体。 */
@Getter
public class RangeNotSatisfiableException extends RuntimeException {

    private final long fileSize;

    public RangeNotSatisfiableException(long fileSize) {
        super("请求的范围不合法");
        this.fileSize = fileSize;
    }
}
