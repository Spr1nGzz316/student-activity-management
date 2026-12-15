package org.xd.activity;

import java.time.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
    private final Setting setting = new Setting(start, start.plusHours(1), 34d, 108d, 100, true);

    private long create() {
        var form = new Activity.Form("签到验收", activities.types().get(0).id(), "讲座", start.plusMinutes(5),
                start.plusHours(2), "G324", start.plusMinutes(5), 20, null, null, List.of());
        return activities.create("admin", form, List.of()).activity().id();
    }

    @BeforeEach
    void prepare() {
        service = new CheckinService(activities, mapper, clock);
        id = create();
        code = activities.publish(id, null).activity().publicCode();
        activities.register(code, new Activity.Registration("同学甲", phone, "软件学院"));
        activities.register(code, new Activity.Registration("同学乙", "13900001002", "通信学院"));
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
        rejects(409, () -> service.enable(unpublished, setting));
        assertEquals(State.UNSET, service.dashboard(id).state());
        assertNull(service.dashboard(id).qr());
        rejects(409, () -> service.scan(code, new Scan("fake"), session));
        for (var wrong : List.of(
                new Setting(start, start, 34d, 108d, 10, true),
                new Setting(start.minusHours(2), start.minusHours(1), 34d, 108d, 10, true),
                new Setting(start, start.plusHours(3), 34d, 108d, 10, true),
                new Setting(start, start.plusMinutes(15), -93d, 108d, 10, true),
                new Setting(start, start.plusMinutes(15), 34d, 182d, 10, true),
                new Setting(start, start.plusMinutes(15), 34d, 108d, 0, true))) {
            rejects(400, () -> service.enable(id, wrong));
        }
        assertEquals(State.UNSET, service.dashboard(id).state());
    }

    @Test
    void scheduledWindowIsHalfOpenAndCanEndBeforeThePass() {
        time = start.minusSeconds(1);
        assertEquals(State.SCHEDULED, service.enable(id, setting).state());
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
        service.enable(id, setting);
        var earlier = start.plusMinutes(20);
        var form = new Activity.Form("已调整时间的活动", activities.types().get(0).id(), "讲座",
                start.plusMinutes(5), earlier, "G324", start, 20, null, null, List.of());
        activities.edit(id, form, List.of());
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

    @Test
    void qrRotationDoesNotRevokeAnIssuedPassAndTwoMinutesIsTheExactCutoff() {
        var screen = service.enable(id, setting);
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
        var screen = service.enable(id, setting);
        var pass = scan(screen);
        long other = create();
        String otherCode = activities.publish(other, null).activity().publicCode();
        activities.register(otherCode, new Activity.Registration("同学甲", phone, "软件学院"));
        service.enable(other, setting);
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
        var screen = service.enable(id, setting);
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
        var screen = service.enable(id, setting);
        var pass = scan(screen);
        service.submit(code, entry(scan(screen)), session);
        assertEquals(State.STOPPED, service.stop(id).state());
        rejects(409, () -> scan(screen));
        rejects(409, () -> service.submit(code, entry(pass), session));
        var reopened = service.enable(id, setting);
        rejects(410, () -> scan(screen));
        rejects(410, () -> service.submit(code, entry(pass), session));
        var another = scan(reopened);
        activities.delete(id);
        rejects(404, () -> service.dashboard(id));
        rejects(404, () -> scan(reopened));
        rejects(404, () -> service.submit(code, entry(another), session));
        assertEquals(1, mapper.checkedInCount(id));
    }
}
