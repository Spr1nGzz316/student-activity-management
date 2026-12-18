package org.xd.activity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

// Spring 在认证后清除密码。保留登录时的版本指纹，供其他设备在下一次请求时检查。
final class AdminPrincipal extends User {
    private final byte[] version;

    AdminPrincipal(String name, String hash) {
        super(name, hash, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        version = fingerprint(hash);
    }

    boolean matchesVersion(String hash) {
        return hash != null && MessageDigest.isEqual(version, fingerprint(hash));
    }

    private static byte[] fingerprint(String hash) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(hash.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
