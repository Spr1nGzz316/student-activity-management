package org.xd.activity;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import org.xd.activity.Checkin.DisplayCode;

// 现有部署只有一个后端实例。大屏和管理窗口共享一张码，扫码本身不能生成新码。
final class CheckinCodes {
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<Long, DisplayCode> screens = new ConcurrentHashMap<>();

    String randomValue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    DisplayCode display(long id, LocalDateTime now, LocalDateTime close, int refreshIntervalSeconds) {
        DisplayCode current = screens.get(id);
        if (current != null && now.isBefore(current.expiresAt()) && !current.expiresAt().isAfter(close)) {
            return current;
        }
        screens.values().removeIf(value -> !now.isBefore(value.expiresAt()));
        LocalDateTime expiry = now.plusSeconds(refreshIntervalSeconds);
        DisplayCode next = new DisplayCode(randomValue(), close.isBefore(expiry) ? close : expiry);
        screens.put(id, next);
        return next;
    }

    boolean matches(long id, String value, LocalDateTime now) {
        DisplayCode current = screens.get(id);
        return current != null && now.isBefore(current.expiresAt()) && current.code().equals(value);
    }

    void revoke(long id) {
        screens.remove(id);
    }

    // 凭证只在扫码的浏览器会话中有效，数据库不保存明文或会话 ID。
    static String tokenHash(String token, String sessionId) {
        try {
            byte[] bytes = (sessionId + ":" + token).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
