package com.aaalife.common;

import java.util.List;

/**
 * 通用分页结果：{ items, page, size, total, totalPages }。
 */
public record PageResult<T>(List<T> items, int page, int size, long total, long totalPages) {
}
