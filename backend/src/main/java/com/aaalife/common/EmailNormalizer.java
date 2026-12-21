package com.aaalife.common;

import java.text.Normalizer;
import java.util.Locale;

/**
 * 邮箱统一规范化（安全审查 H-01）：NFKC → strip → lowercase(Locale.ROOT)。
 *
 * <p>数据库 user.email 与 email_verification_code.email 已改为 utf8mb4_bin 精确比较。
 * 所有邮箱入口（注册、发码、重置、管理员初始化）都先走这里，保证同一规范化语义；
 * NFKC 只折叠“兼容字符”（全角/半角等），<b>不会</b>折叠重音（á 仍为 á）与大小写以外
 * 的等价类（ß 仍为 ß），因此重音变体不会命中他人账号。</p>
 */
public final class EmailNormalizer {

    private EmailNormalizer() {
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .strip()
                .toLowerCase(Locale.ROOT);
    }
}
