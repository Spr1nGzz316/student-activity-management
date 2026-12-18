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
    private record Screen(long version, DisplayCode qr) {}
    private final ConcurrentHashMap<Long, Screen> screens = new ConcurrentHashMap<>();

    String randomValue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    DisplayCode display(long id, long version, LocalDateTime now, LocalDateTime close, int refreshIntervalSeconds) {
        Screen current = screens.get(id);
        if (current != null && current.version() == version && now.isBefore(current.qr().expiresAt())
                && !current.qr().expiresAt().isAfter(close)) {
            return current.qr();
        }
        screens.values().removeIf(value -> !now.isBefore(value.qr().expiresAt()));
        LocalDateTime expiry = now.plusSeconds(refreshIntervalSeconds);
        DisplayCode next = new DisplayCode(randomValue(), close.isBefore(expiry) ? close : expiry);
        screens.put(id, new Screen(version, next));
        return next;
    }

    boolean matches(long id, long version, String value, LocalDateTime now) {
        Screen current = screens.get(id);
        return current != null && current.version() == version && now.isBefore(current.qr().expiresAt())
                && current.qr().code().equals(value);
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
