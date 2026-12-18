package org.xd.activity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

// 列表、详情与公开页面使用同一份活动数据，不在表内重复存储人数和状态。
public record Activity(
        long id, long typeId, String typeName, String name, String description,
        LocalDateTime startTime, LocalDateTime endTime, String location,
        LocalDateTime registrationDeadline, int capacity, String liveUrl,
        String publicCode, LocalDateTime publishedAt, LocalDateTime pageExpiresAt,
        long registeredCount, Status status, long version, String demoScenario) {

    public enum Status { UNPUBLISHED, OPEN, CLOSED, ENDED }

    public record Type(long id, String name) {}
    public record Attachment(long id, String name) {}
    public record Detail(Activity activity, List<Attachment> attachments) {}
    public record Page(List<Activity> items, long total, int page, int pageSize) {}

    public record Search(String keyword, Long typeId, Status status,
                         LocalDate from, LocalDate to, int page) {}

    public record Form(String name, Long typeId, String description, LocalDateTime startTime,
                       LocalDateTime endTime, String location, LocalDateTime registrationDeadline,
                       Integer capacity, String liveUrl, LocalDateTime pageExpiresAt,
                       List<Long> removeAttachmentIds, Long version) {}

    public record Publication(LocalDateTime pageExpiresAt, Long version) {}
    public record VersionRequest(Long version) {}
    public record Registration(String name, String phone, String college) {}

    // 报名表单与管理端名单使用不同的对象，名单中不返回完整手机号。
    public record RosterQuery(String keyword, Integer page, Boolean checkedIn) {}
    public record Participant(long id, String name, String maskedPhone, String college,
                              LocalDateTime registeredAt, LocalDateTime checkedInAt, String checkinMethod,
                              boolean selfCheckinBlocked, long checkinVersion) {}
    public record Roster(List<Participant> items, long total, int page, int pageSize,
                         long registeredCount, int capacity, long checkedInCount) {}
}
