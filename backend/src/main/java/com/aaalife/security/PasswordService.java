package com.aaalife.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 密码/验证码 BCrypt 工具（spring-security-crypto，不引入 Spring Security 完整安全链）。
 *
 * <p>BCrypt 只接受 72 字节以内的输入：常规密码直接用 BCrypt；若 8-32 位密码包含大量
 * 多字节字符导致 UTF-8 超过 72 字节，则先做 SHA-256 十六进制预哈希（64 字节）再 BCrypt，
 * 这样“8-32 位”契约不会因为多字节字符而 500。校验时采用同一规则。</p>
 */
@Component
public class PasswordService {

    private static final int BCRYPT_MAX_BYTES = 72;
    private static final int BCRYPT_STRENGTH = 10;
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder(BCRYPT_STRENGTH);

    public String hash(String raw) {
        return ENCODER.encode(prepare(raw));
    }

    public boolean matches(String raw, String encoded) {
        if (raw == null || encoded == null || encoded.isBlank()) {
            return false;
        }
        try {
            return ENCODER.matches(prepare(raw), encoded);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String prepare(String raw) {
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= BCRYPT_MAX_BYTES) {
            return raw;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
