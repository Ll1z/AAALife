package com.aaalife.common;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 手写业务校验用的小工具：收集“字段 -> 错误信息”，一次性抛出 40001。
 */
public class FieldErrorCollector {

    private final Map<String, String> errors = new LinkedHashMap<>();

    public FieldErrorCollector add(String field, String message) {
        errors.putIfAbsent(field, message);
        return this;
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    public void throwIfAny() {
        if (!errors.isEmpty()) {
            throw BusinessException.validation(errors);
        }
    }

    public Map<String, String> asMap() {
        return errors;
    }
}
