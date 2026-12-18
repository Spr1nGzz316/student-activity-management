package org.xd.activity;

import java.time.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.xd.activity.Checkin.*;
import static org.junit.jupiter.api.Assertions.*;

// 在单个可回滚事务中推进签到时钟，不改系统时间，也不用真的等两分钟。
@SpringBootTest
@Transactional
class CheckinServiceIT {
    @Autowired ActivityService activities;
    @Autowired CheckinMapper mapper;
    @Autowired JdbcTemplate jdbc;
    private final ZoneId zone = ZoneId.of("Asia/Shanghai");
    private final LocalDateTime start = LocalDateTime.now(zone).withNano(0).plusMinutes(1);
    private LocalDateTime time = start;
    private final Clock clock = new Clock() {
        public Instant instant() { return time.atZone(zone).toInstant(); }
        public ZoneId getZone() { return zone; }
        public Clock withZone(ZoneId other) { return Clock.fixed(instant(), other); }
    };
    private CheckinService service;
    private long id;
    private String code;
    private final String phone = "13900001001";
    private final String session = "扫码人";
    private final Setting setting = new Setting(start, start.plusHours(1), 34d, 108d, 100, true, null, 0);

    private long create() {
        var form = new Activity.Form("签到验收", activities.types().get(0).id(), "讲座", start.plusMinutes(5),
                start.plusHours(2), "G324", start.plusMinutes(5), 20, null, null, List.of(), null);
        return activities.create("admin", form, List.of()).activity().id();
    }

    @BeforeEach
    void prepare() {
        service = new CheckinService(activities, mapper, clock);
        id = create();
        code = publish(id).activity().publicCode();
        activities.register(code, new Activity.Registration("同学甲", phone, "软件学院"));
        activities.register(code, new Activity.Registration("同学乙", "13900001002", "通信学院"));
    }

    private long version(long activityId) {
        return activities.detail(activityId).activity().version();
    }

    private Activity.Detail publish(long activityId) {
        return activities.publish(activityId, new Activity.Publication(null, version(activityId)));
    }

    private static Activity.Form withVersion(Activity.Form f, long version) {
        return new Activity.Form(f.name(), f.typeId(), f.description(), f.startTime(), f.endTime(), f.location(),
                f.registrationDeadline(), f.capacity(), f.liveUrl(), f.pageExpiresAt(), f.removeAttachmentIds(), version);
    }

    private Dashboard enable(long activityId, Setting s) {
        var existing = mapper.setting(activityId);
        return service.enable(activityId, new SettingForm(s.opensAt(), s.closesAt(), s.latitude(), s.longitude(),
                s.radiusMeters(), s.refreshIntervalSeconds(), existing == null ? 0L : existing.version(), version(activityId)));
    }

    private Dashboard stop(long activityId) {
        return service.stop(activityId, new SettingVersion(mapper.setting(activityId).version(), version(activityId)));
    }

    private Pass scan(Dashboard screen) {
        return service.scan(screen.publicCode(), new Scan(screen.qr().code()), session);
    }

    private Submission entry(Pass pass) {
        return new Submission(pass.token(), phone, 34.0008, 108d);
    }

    private void rejects(int status, Runnable request) {
        assertEquals(status, assertThrows(ActivityProblem.class, request::run).status.value());
    }

    @Test
    void requiresPublicationAndValidTimesAndRange() {
        long unpublished = create();
        rejects(409, () -> service.dashboard(unpublished));
        rejects(409, () -> enable(unpublished, setting));
        assertEquals(State.UNSET, service.dashboard(id).state());
        assertNull(service.dashboard(id).qr());
        rejects(409, () -> service.scan(code, new Scan("fake"), session));
        for (var wrong : List.of(
                new Setting(start, start, 34d, 108d, 10, true, null, 0),
                new Setting(start.minusHours(2), start.minusHours(1), 34d, 108d, 10, true, null, 0),
                new Setting(start, start.plusHours(3), 34d, 108d, 10, true, null, 0),
                new Setting(start, start.plusMinutes(15), -93d, 108d, 10, true, null, 0),
                new Setting(start, start.plusMinutes(15), 34d, 182d, 10, true, null, 0),
                new Setting(start, start.plusMinutes(15), 34d, 108d, 0, true, null, 0))) {
            rejects(400, () -> enable(id, wrong));
        }
        assertEquals(State.UNSET, service.dashboard(id).state());
    }

    @Test
    void scheduledWindowIsHalfOpenAndCanEndBeforeThePass() {
        time = start.minusSeconds(1);
        assertEquals(State.SCHEDULED, enable(id, setting).state());
        assertNull(service.dashboard(id).qr());
        rejects(409, () -> service.scan(code, new Scan("fake"), session));
        time = start;
        assertEquals(State.OPEN, service.dashboard(id).state());
        time = setting.closesAt().minusSeconds(5);
        var screen = service.dashboard(id);
        assertEquals(setting.closesAt(), screen.qr().expiresAt());
        Pass pass = scan(screen);
        time = setting.closesAt();
        rejects(409, () -> service.submit(code, entry(pass), session));
        assertEquals(State.ENDED, service.dashboard(id).state());
        assertNull(service.dashboard(id).qr());
    }

    @Test
    void shorteningTheActivityAlsoShortensTheScreenAndSubmissionWindow() {
        enable(id, setting);
        var earlier = start.plusMinutes(20);
        var form = new Activity.Form("已调整时间的活动", activities.types().get(0).id(), "讲座",
                start.plusMinutes(5), earlier, "G324", start, 20, null, null, List.of(), null);
        activities.edit(id, withVersion(form, version(id)), List.of());
        time = earlier.minusSeconds(10);
        var screen = service.dashboard(id);
        assertEquals(earlier, screen.endTime());
        assertEquals(earlier, screen.setting().closesAt());
        assertEquals(earlier, screen.qr().expiresAt());
        Pass pass = scan(screen);
        assertEquals(earlier, pass.closesAt());
        time = earlier;
        rejects(409, () -> service.submit(code, entry(pass), session));
        assertEquals(State.ENDED, service.dashboard(id).state());
    }

    private void reschedule(LocalDateTime end) {
        var form = new Activity.Form("活动改期", activities.types().get(0).id(), "讲座",
                start.minusHours(2), end, "G324", start.minusHours(3), 20, null, null, List.of(), null);
        activities.edit(id, withVersion(form, version(id)), List.of());
    }

    @Test
    void extendingAfterEarlyEndRequiresExplicitReopeningWithFreshCredentials() {
        var open = new Setting(start.minusHours(1), start.plusHours(1), 34d, 108d, 100, true, 120, 0);
        var screen = enable(id, open);
        var unused = scan(screen);
        service.submit(code, entry(scan(screen)), session);
        var other = new Submission(unused.token(), "13900001002", 34d, 108d);
        reschedule(start.minusMinutes(5));
        assertEquals(State.ENDED, service.dashboard(id).state());
        reschedule(start.plusHours(2));
        assertEquals(State.STOPPED, service.dashboard(id).state());
        assertNull(service.dashboard(id).qr());
        rejects(409, () -> scan(screen));
        rejects(409, () -> service.submit(code, other, session));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM checkin_token WHERE activity_id=? AND used_at IS NULL",
                Integer.class, id));
        var reopened = enable(id, open);
        assertEquals(1, reopened.checkedInCount());
        assertNotEquals(screen.qr().code(), reopened.qr().code());
        rejects(410, () -> scan(screen));
        rejects(410, () -> service.submit(code, other, session));
        service.submit(code, new Submission(scan(reopened).token(), "13900001002", 34d, 108d), session);
    }

    @Test
    void extensionCannotUndoShorterDeadlineOrRestoreAnImpossibleWindow() {
        enable(id, setting);
        var earlier = start.plusMinutes(10);
        reschedule(earlier);
        reschedule(start.plusHours(2));
        assertEquals(earlier, service.dashboard(id).setting().closesAt());
        time = earlier;
        assertEquals(State.ENDED, service.dashboard(id).state());
        var later = new Setting(start.plusMinutes(30), start.plusHours(1), 34d, 108d, 100, true, 60, 0);
        assertEquals(State.SCHEDULED, enable(id, later).state());
        reschedule(start.plusMinutes(20));
        reschedule(start.plusHours(2));
        assertEquals(State.STOPPED, service.dashboard(id).state());
    }

    @ParameterizedTest
    @ValueSource(ints = {15, 30, 60, 120})
    void selectedIntervalIsSharedAndOnlyNaturalRotationKeepsIssuedPasses(int interval) {
        var options = new Setting(start, start.plusHours(1), 34d, 108d, 100, true, interval, 0);
        var first = enable(id, options);
        assertEquals(interval, first.setting().refreshIntervalSeconds());
        assertEquals(start.plusSeconds(interval), first.qr().expiresAt());
        time = first.qr().expiresAt().minusSeconds(1);
        assertEquals(first.qr(), service.dashboard(id).qr());
        var pass = scan(first);
        assertEquals(time.plusMinutes(2), pass.expiresAt());
        time = first.qr().expiresAt();
        rejects(410, () -> scan(first));
        var second = service.dashboard(id);
        assertNotEquals(first.qr().code(), second.qr().code());
        assertEquals(time.plusSeconds(interval), second.qr().expiresAt());
        service.submit(code, entry(pass), session);
        rejects(410, () -> service.submit(code, entry(pass), session));
        var unused = scan(second);
        int another = interval == 15 ? 120 : 15;
        var changed = enable(id, new Setting(start, time.plusSeconds(4), 34d, 108d, 100, true, another, 0));
        assertEquals(another, changed.setting().refreshIntervalSeconds());
        assertEquals(time.plusSeconds(4), changed.qr().expiresAt());
        assertEquals(1, changed.checkedInCount());
        rejects(410, () -> scan(second));
        rejects(410, () -> service.submit(code, entry(unused), session));
    }

    @Test
    void missingIntervalDefaultsToThirtyAndInvalidChangesLeaveTheCodeAndPassIntact() {
        var current = enable(id, setting);
        assertEquals(30, current.setting().refreshIntervalSeconds());
        var pass = scan(current);
        for (int invalid : new int[]{-15, 0, 1, 14, 16, 29, 31, 45, 61, 119, 121, Integer.MAX_VALUE}) {
            var options = new Setting(start, setting.closesAt(), 34d, 108d, 100, true, invalid, 0);
            rejects(400, () -> enable(id, options));
        }
        assertEquals(current.qr(), service.dashboard(id).qr());
        assertEquals(30, mapper.setting(id).refreshIntervalSeconds());
        service.submit(code, entry(pass), session);
    }

    @Test
    void refreshIntervalsAreIndependentForDifferentActivities() {
        long second = create();
        var other = publish(second);
        var slow = enable(other.activity().id(), new Setting(start, setting.closesAt(), 34d, 108d, 100, true, 120, 0));
        var fast = enable(id, new Setting(start, setting.closesAt(), 34d, 108d, 100, true, 15, 0));
        time = start.plusSeconds(15);
        assertEquals(slow.qr(), service.dashboard(second).qr());
        assertNotEquals(fast.qr().code(), service.dashboard(id).qr().code());
    }

    @Test
    void qrRotationDoesNotRevokeAnIssuedPassAndTwoMinutesIsTheExactCutoff() {
        var screen = enable(id, setting);
        Pass first = scan(screen);
        assertEquals(start.plusMinutes(2), first.expiresAt());
        time = start.plusSeconds(29);
        Pass second = scan(screen);
        time = start.plusSeconds(30);
        rejects(410, () -> scan(screen));
        assertNotEquals(screen.qr().code(), service.dashboard(id).qr().code());
        time = start.plusMinutes(2);
        rejects(410, () -> service.submit(code, entry(first), session));
        assertEquals(time, service.submit(code, entry(second), session).checkedInAt());
    }

    @Test
    void oneScanCannotBeReplayedInAnotherSessionOrAtAnotherActivity() {
        var screen = enable(id, setting);
        var pass = scan(screen);
        long other = create();
        String otherCode = publish(other).activity().publicCode();
        activities.register(otherCode, new Activity.Registration("同学甲", phone, "软件学院"));
        enable(other, setting);
        rejects(410, () -> service.scan(otherCode, new Scan(screen.qr().code()), session));
        rejects(410, () -> service.submit(otherCode, entry(pass), session));
        rejects(410, () -> service.submit(code, entry(pass), "其他浏览器"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM checkin_token WHERE activity_id=? AND token_hash=?",
                Integer.class, id, CheckinCodes.tokenHash(pass.token(), session)));
        service.submit(code, entry(pass), session);
        rejects(410, () -> service.submit(code, new Submission(pass.token(),"13900001002",34d,108d), session));
        assertEquals(1, service.dashboard(id).checkedInCount());
        assertEquals(0, service.dashboard(other).checkedInCount());
    }

    @Test
    void failedValidationIsRetryableAndDuplicatesNeverOverwriteTheRecord() {
        var screen = enable(id, setting);
        var pass = scan(screen);
        for (Submission wrong : List.of(new Submission(pass.token(), "123", 34d, 108d),
                new Submission(pass.token(), "13900001999", 34d, 108d),
                new Submission(pass.token(), phone, null, 108d),
                new Submission(pass.token(), phone, 34.001, 108d))) {
            rejects(400, () -> service.submit(code, wrong, session));
        }
        assertEquals(0, service.dashboard(id).checkedInCount());
        var accepted = service.submit(code, new Submission(pass.token(), "139-0000-1001", 34d, 108d), session);
        time = start.plusSeconds(10);
        var next = scan(screen);
        rejects(409, () -> service.submit(code, entry(next), session));
        var all = activities.roster(id, "", 1);
        assertEquals(2, all.total());
        assertEquals(1, all.checkedInCount());
        var in = activities.roster(id, "1001", 1, true);
        assertEquals(1, in.total());
        assertEquals("139****1001", in.items().get(0).maskedPhone());
        assertEquals(accepted.checkedInAt(), in.items().get(0).checkedInAt());
        var out = activities.roster(id, "", 1, false);
        assertEquals(1, out.total());
        assertNull(out.items().get(0).checkedInAt());
    }

    @Test
    void stoppingReopeningAndDeletingRevokeAccessButKeepCheckinHistory() {
        var screen = enable(id, setting);
        var pass = scan(screen);
        service.submit(code, entry(scan(screen)), session);
        assertEquals(State.STOPPED, stop(id).state());
        rejects(409, () -> scan(screen));
        rejects(409, () -> service.submit(code, entry(pass), session));
        var reopened = enable(id, setting);
        rejects(410, () -> scan(screen));
        rejects(410, () -> service.submit(code, entry(pass), session));
        var another = scan(reopened);
        activities.delete(id, version(id));
        rejects(404, () -> service.dashboard(id));
        rejects(404, () -> scan(reopened));
        rejects(404, () -> service.submit(code, entry(another), session));
        assertEquals(1, mapper.checkedInCount(id));
    }
}
