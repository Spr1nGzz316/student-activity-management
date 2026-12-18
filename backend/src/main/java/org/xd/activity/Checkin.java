package org.xd.activity;

import java.time.LocalDateTime;

// 管理端的签到设置和参加者能看到的扫码结果分开，避免公开现场中心坐标。
public final class Checkin {
    private Checkin() {}

    public enum State { UNSET, SCHEDULED, OPEN, STOPPED, ENDED }
    public record Setting(LocalDateTime opensAt, LocalDateTime closesAt, Double latitude, Double longitude,
                          Integer radiusMeters, Boolean enabled, Integer refreshIntervalSeconds, long version) {}
    public record SettingForm(LocalDateTime opensAt, LocalDateTime closesAt, Double latitude, Double longitude,
                              Integer radiusMeters, Integer refreshIntervalSeconds, Long version, Long activityVersion) {}
    public record SettingVersion(Long version, Long activityVersion) {}
    public record DisplayCode(String code, LocalDateTime expiresAt) {}
    public record Dashboard(String name, String location, String publicCode,
                            LocalDateTime startTime, LocalDateTime endTime,
                            long registeredCount, long checkedInCount, State state,
                            Setting setting, DisplayCode qr, LocalDateTime serverTime,
                            long settingVersion, long activityVersion) {}

    public enum Operation { MANUAL_CHECKIN, REVOKE, REVOKE_AND_BLOCK, RESTORE_SELF_CHECKIN }
    public record OperationForm(Operation action, Long expectedVersion) {}
    public record RegistrationState(long registrationId, boolean selfCheckinBlocked, long checkinVersion) {}
    public record Attendance(LocalDateTime checkedInAt, String checkinMethod, Long operatorAdministratorId) {}
    // Both the mutation and the independent readback return effective state only; never expose the operator.
    public record AttendanceView(long registrationId, String checkinMethod, LocalDateTime checkedInAt,
                                 boolean selfCheckinBlocked, long checkinVersion) {}

    public record Scan(String code) {}
    public record Pass(String name, String location, String token, LocalDateTime expiresAt,
                       LocalDateTime closesAt, LocalDateTime serverTime) {}
    public record Submission(String token, String phone, Double latitude, Double longitude) {}
    public record Receipt(LocalDateTime checkedInAt) {}
}
