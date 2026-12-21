package com.aaalife.security;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 管理员登录限流的可信客户端 IP 解析（docs/13 §1.3；安全修复：XFF 可伪造绕过）。
 *
 * <p>规则：仅当直连 {@code remoteAddr} 属于 loopback / 私有网段（127/8、::1、10/8、172.16/12、
 * 192.168/16、fc00::/7；含 IPv4-mapped IPv6）时才采信 {@code X-Forwarded-For} 第一段
 * （生产经 Caddy 用 {@code header_up X-Forwarded-For {remote_host}} 覆盖客户端值）；
 * 否则忽略 XFF、一律使用 remoteAddr。直接公网暴露 backend 时客户端无法通过伪造 XFF 改变限流 IP 键。</p>
 *
 * <p>纯静态 helper，无 Servlet 依赖，便于单测（见 backend/scripts/admin-smoke.mjs 的 jshell 校验）。</p>
 */
public final class ClientIpResolver {

    private static final int MAX_IP_LENGTH = 128;

    private ClientIpResolver() {
    }

    /**
     * @param remoteAddr      HttpServletRequest#getRemoteAddr()（实际 TCP 对端）
     * @param xForwardedFor   X-Forwarded-For 原始请求头（可空）
     * @return 用于限流键的客户端 IP（受信代理场景取 XFF 第一段；否则取 remoteAddr）
     */
    public static String resolve(String remoteAddr, String xForwardedFor) {
        String remote = cap(remoteAddr == null ? "" : remoteAddr.strip());
        if (isTrustedProxy(remote) && xForwardedFor != null && !xForwardedFor.isBlank()) {
            int comma = xForwardedFor.indexOf(',');
            String first = (comma >= 0 ? xForwardedFor.substring(0, comma) : xForwardedFor).strip();
            if (!first.isEmpty()) {
                return cap(first);
            }
        }
        return remote;
    }

    /**
     * remoteAddr 是否为可信代理（loopback / RFC1918 私有 / IPv6 ULA fc00::/7 / IPv4-mapped 等价形式）。
     * 解析失败（或非数值主机名）一律按“不可信”处理，使用 remoteAddr 本身。
     */
    public static boolean isTrustedProxy(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return false;
        }
        String addr = remoteAddr.strip();
        if (addr.startsWith("[") && addr.endsWith("]")) {
            addr = addr.substring(1, addr.length() - 1);
        }
        int zone = addr.indexOf('%');
        if (zone >= 0) {
            addr = addr.substring(0, zone);
        }
        try {
            byte[] bytes = InetAddress.getByName(addr).getAddress();
            if (bytes.length == 4) {
                return isTrustedIpv4(bytes, 0);
            }
            if (bytes.length == 16) {
                // IPv4-mapped IPv6: ::ffff:a.b.c.d
                boolean mapped = true;
                for (int i = 0; i < 10; i++) {
                    if (bytes[i] != 0) {
                        mapped = false;
                        break;
                    }
                }
                if (mapped && (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF) {
                    return isTrustedIpv4(bytes, 12);
                }
                // ::1 loopback
                boolean loopback = true;
                for (int i = 0; i < 15; i++) {
                    if (bytes[i] != 0) {
                        loopback = false;
                        break;
                    }
                }
                if (loopback && bytes[15] == 1) {
                    return true;
                }
                // fc00::/7 unique local
                return (bytes[0] & 0xFE) == 0xFC;
            }
            return false;
        } catch (UnknownHostException | SecurityException ex) {
            return false;
        }
    }

    /** 127/8、10/8、172.16/12、192.168/16。 */
    private static boolean isTrustedIpv4(byte[] b, int offset) {
        int b0 = b[offset] & 0xFF;
        int b1 = b[offset + 1] & 0xFF;
        if (b0 == 127 || b0 == 10) {
            return true;
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true;
        }
        return b0 == 192 && b1 == 168;
    }

    private static String cap(String value) {
        return value.length() <= MAX_IP_LENGTH ? value : value.substring(0, MAX_IP_LENGTH);
    }
}
