package com.aaalife.common;

import java.util.Locale;

/**
 * 原始文件名清理：只保留 basename、去除控制字符、限制 255 字符；存储名与用户输入完全无关（UUID）。
 */
public final class FileNameUtils {

    private static final int MAX_ORIGINAL_NAME_LENGTH = 255;
    private static final int MAX_TITLE_LENGTH = 100;

    private FileNameUtils() {
    }

    public static String cleanOriginalName(String raw) {
        if (raw == null) {
            return "";
        }
        int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String name = slash >= 0 ? raw.substring(slash + 1) : raw;
        StringBuilder builder = new StringBuilder(name.length());
        name.codePoints()
                .filter(codePoint -> !Character.isISOControl(codePoint))
                .forEach(builder::appendCodePoint);
        return builder.toString().strip();
    }

    /** 取小写扩展名；无扩展名或含非法字符时返回 null。 */
    public static String extensionOf(String name) {
        if (name == null) {
            return null;
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ext.matches("[a-z0-9]{1,16}") ? ext : null;
    }

    /**
     * 下载用原始文件名：空名/仅扩展名回退为 unnamed.{ext}，超长时截断主文件名并保留扩展名。
     */
    public static String finalizeOriginalName(String cleaned, String ext) {
        String fallback = "unnamed." + ext;
        if (cleaned == null || cleaned.isEmpty()) {
            return fallback;
        }
        if (cleaned.length() == ext.length() + 1 && cleaned.charAt(0) == '.') {
            return fallback;
        }
        if (TextUtils.length(cleaned) <= MAX_ORIGINAL_NAME_LENGTH) {
            return cleaned;
        }
        String base = cleaned;
        int lastDot = cleaned.lastIndexOf('.');
        if (lastDot > 0) {
            base = cleaned.substring(0, lastDot);
        }
        int maxBaseLength = MAX_ORIGINAL_NAME_LENGTH - ext.length() - 1;
        String truncatedBase = TextUtils.truncate(base, maxBaseLength);
        if (truncatedBase.isBlank()) {
            return fallback;
        }
        return truncatedBase + "." + ext;
    }

    /** 上传未填标题时：取原文件名去扩展名，截断到 100 字符；空白回退“未命名”。 */
    public static String titleFromOriginalName(String originalName) {
        String base = originalName == null ? "" : originalName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        base = base.strip();
        if (base.isEmpty()) {
            base = "未命名";
        }
        return TextUtils.truncate(base, MAX_TITLE_LENGTH);
    }

    /** 头像/素材的存储相对路径必须位于 upload 根目录内（额外防御）。 */
    public static boolean looksLikeSafeRelativeKey(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        if (key.startsWith("/") || key.startsWith("\\") || key.contains("..") || key.contains(":")) {
            return false;
        }
        return true;
    }
}
