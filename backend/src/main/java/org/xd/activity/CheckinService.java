package org.xd.activity;

import java.time.*;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.xd.activity.Checkin.*;
import static org.xd.activity.ActivityProblem.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CheckinService {
    private final ActivityService activities;
    private final CheckinMapper mapper;
    private final CheckinCodes codes = new CheckinCodes();
    private final Clock clock;

    @Autowired
    public CheckinService(ActivityService activities, CheckinMapper mapper) {
        this(activities, mapper, Clock.system(ZoneId.of("Asia/Shanghai")));
    }

    CheckinService(ActivityService activities, CheckinMapper mapper, Clock clock) {
        this.activities = activities;
        this.mapper = mapper;
        this.clock = clock;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    }

    // 与修改、删除、报名共用活动行锁。取得锁后再取时间，防止排队期间凭证或签到时段已过期。
    private Activity published(long id) {
        Activity row = ActivityService.formal(activities.lock(id));
        if (row.publishedAt() == null) throw conflict("活动尚未发布，无法管理签到");
        return row;
    }

    private static LocalDateTime closeTime(Activity a, Setting s) {
        return s.closesAt().isBefore(a.endTime()) ? s.closesAt() : a.endTime();
    }

    private static State state(Activity a, Setting s, LocalDateTime time) {
        if (!time.isBefore(a.endTime())) return State.ENDED;
        if (s == null) return State.UNSET;
        if (!s.enabled()) return State.STOPPED;
        if (!time.isBefore(s.closesAt()) || !s.opensAt().isBefore(a.endTime())) return State.ENDED;
        return time.isBefore(s.opensAt()) ? State.SCHEDULED : State.OPEN;
    }

    private static void requireOpen(Activity a, Setting s, LocalDateTime time) {
        switch (state(a, s, time)) {
            case UNSET -> throw conflict("本场活动尚未开启签到");
            case SCHEDULED -> throw conflict("签到尚未开始，请在开放后重新扫码");
            case STOPPED, ENDED -> throw conflict("签到已结束，当前无法签到");
            case OPEN -> { }
        }
    }

    public Dashboard dashboard(long id) {
        return overview(published(id));
    }

    private Dashboard overview(Activity a) {
        Setting s = mapper.setting(a.id());
        long count = mapper.checkedInCount(a.id());
        LocalDateTime time = now();
        State state = state(a, s, time);
        DisplayCode qr = state == State.OPEN
                ? codes.display(a.id(), s.version(), time, closeTime(a, s), s.refreshIntervalSeconds()) : null;
        // 活动时间可能在别的窗口被提前。管理页和投屏显示实际截止时间，和提交校验一致。
        if (s != null && s.opensAt().isBefore(a.endTime()) && s.closesAt().isAfter(a.endTime())) {
            s = new Setting(s.opensAt(), a.endTime(), s.latitude(), s.longitude(), s.radiusMeters(),
                    s.enabled(), s.refreshIntervalSeconds(), s.version());
        }
        return new Dashboard(a.name(), a.location(), a.publicCode(), a.startTime(), a.endTime(), a.registeredCount(), count,
                state, s, qr, time, settingVersion(s), a.version());
    }

    private static long settingVersion(Setting current) { return current == null ? 0 : current.version(); }

    public Dashboard enable(long id, SettingForm form) {
        long expected = requireVersion(form.version(), 0);
        long activityVersion = requireVersion(form.activityVersion(), 1);
        Activity a = published(id);
        var current = mapper.setting(id);
        if (a.version() != activityVersion || settingVersion(current) != expected) throw checkinVersion();
        LocalDateTime start = ActivityService.validTime(form.opensAt(), "签到开始时间");
        LocalDateTime end = ActivityService.validTime(form.closesAt(), "签到结束时间");
        if (!end.isAfter(start)) throw invalid("签到结束时间必须晚于开始时间");
        if (!end.isAfter(now())) throw invalid("签到结束时间必须晚于当前时间");
        if (end.isAfter(a.endTime())) throw invalid("签到不能晚于活动结束时间");
        validateCoordinates(form.latitude(), form.longitude());
        if (form.radiusMeters() == null || form.radiusMeters() <= 0) throw invalid("签到半径必须为正整数");
        // 旧客户端没有此字段。换码周期不改变扫码后两分钟的凭证期限。
        int interval = form.refreshIntervalSeconds() == null ? 30 : form.refreshIntervalSeconds();
        if (interval != 15 && interval != 30 && interval != 60 && interval != 120) {
            throw invalid("二维码刷新间隔请选择 15、30、60 或 120 秒");
        }
        var next = new Setting(start, end, form.latitude(), form.longitude(), form.radiusMeters(), true, interval, expected);
        if (current == null) {
            try {
                if (mapper.create(id, next) != 1) throw checkinVersion();
            } catch (DuplicateKeyException e) {
                // 首次写入不允许用 upsert 覆盖已有设置。
                throw checkinVersion();
            }
        } else if (mapper.update(id, next) != 1) {
            throw checkinVersion();
        }
        mapper.revoke(id);
        return overview(a);
    }

    public Dashboard stop(long id, SettingVersion form) {
        long expected = requireVersion(form.version(), 0);
        long activityVersion = requireVersion(form.activityVersion(), 1);
        Activity a = published(id);
        var current = mapper.setting(id);
        if (a.version() != activityVersion || settingVersion(current) != expected) throw checkinVersion();
        if (current == null) throw conflict("尚未设置签到");
        if (mapper.stop(id, expected) != 1) throw checkinVersion();
        mapper.revoke(id);
        return overview(a);
    }


    private long managingOperator(long id, String username) {
        if (username == null) throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请先登录");
        Long operator = mapper.managingOperator(id, username);
        if (operator == null) throw new ActivityProblem(HttpStatus.FORBIDDEN, "无权修正本场活动签到");
        return operator;
    }

    private static ActivityProblem staleAttendance() {
        return conflict("该报名的签到状态已变化，请刷新记录后再操作");
    }

    private static final Attendance NO_ATTENDANCE = new Attendance(null, null, null);

    private RegistrationState lockAttendanceRegistration(long id, long registrationId) {
        RegistrationState result = mapper.lockRegistration(id, registrationId);
        if (result == null) throw new ActivityProblem(HttpStatus.NOT_FOUND, "未找到本场活动的报名记录");
        return result;
    }

    private Attendance effective(long registrationId) {
        Attendance row = mapper.attendance(registrationId);
        return row == null ? NO_ATTENDANCE : row;
    }

    private static AttendanceView attendanceView(RegistrationState r, Attendance entry) {
        return new AttendanceView(r.registrationId(), entry.checkinMethod(), entry.checkedInAt(), r.selfCheckinBlocked(), r.checkinVersion());
    }

    public AttendanceView attendanceDetail(long id, long registrationId, String username) {
        published(id);
        managingOperator(id, username);
        RegistrationState row = lockAttendanceRegistration(id, registrationId);
        return attendanceView(row, effective(row.registrationId()));
    }

    public AttendanceView operate(long id, long registrationId, OperationForm form, String username) {
        if (form == null || form.action() == null || form.expectedVersion() == null || form.expectedVersion() < 0) {
            throw invalid("请选择有效的签到操作并刷新记录后重试");
        }
        published(id);
        long operator = managingOperator(id, username);
        RegistrationState row = lockAttendanceRegistration(id, registrationId);
        if (row.checkinVersion() != form.expectedVersion()) throw staleAttendance();
        Attendance before = effective(registrationId), after = before;
        boolean blocked = row.selfCheckinBlocked();
        LocalDateTime time = now();
        switch (form.action()) {
            case MANUAL_CHECKIN -> {
                if (before.checkedInAt() != null) throw staleAttendance();
                LocalDateTime signedAt = time.withNano(0);
                if (mapper.recordManual(registrationId, signedAt, operator) != 1) throw staleAttendance();
                after = new Attendance(signedAt, "MANUAL", operator);
            }
            case REVOKE, REVOKE_AND_BLOCK -> {
                if (before.checkedInAt() == null || mapper.removeAttendance(registrationId) != 1) throw staleAttendance();
                after = NO_ATTENDANCE;
                blocked = form.action() == Operation.REVOKE_AND_BLOCK;
            }
            case RESTORE_SELF_CHECKIN -> {
                if (!blocked) throw staleAttendance();
                blocked = false;
            }
        }
        if (mapper.advance(id, registrationId, blocked, row.checkinVersion()) != 1) throw staleAttendance();
        long next = row.checkinVersion() + 1;
        if (mapper.logOperation(id, registrationId, operator, form.action(), before, after,
                    row.selfCheckinBlocked(), blocked, row.checkinVersion(), next, time) != 1) {
            throw new IllegalStateException("签到操作记录未保存");
        }
        return attendanceView(new RegistrationState(registrationId, blocked, next), after);
    }

    public Pass scan(String publicCode, Scan scan, String sessionId) {
        Activity a = published(activities.idFor(publicCode));
        Setting s = mapper.setting(a.id());
        LocalDateTime time = now();
        requireOpen(a, s, time);
        if (!codes.matches(a.id(), s.version(), scan.code(), time)) {
            throw new ActivityProblem(HttpStatus.GONE, "签到二维码无效或已过期，请重新扫描现场二维码");
        }
        String token = codes.randomValue();
        LocalDateTime expires = time.plusMinutes(2).withNano(0);
        mapper.clearExpired(a.id(), time.withNano(0));
        mapper.issue(a.id(), CheckinCodes.tokenHash(token, sessionId), expires);
        return new Pass(a.name(), a.location(), token, expires, closeTime(a, s), time);
    }

    public Receipt submit(String publicCode, Submission form, String sessionId) {
        Activity a = published(activities.idFor(publicCode));
        Setting s = mapper.setting(a.id());
        LocalDateTime time = now().withNano(0);
        requireOpen(a, s, time);
        if (form.token() == null || form.token().length() != 43) throw expired();
        String hash = CheckinCodes.tokenHash(form.token(), sessionId);
        if (mapper.valid(a.id(), hash, time) != 1) throw expired();
        String phone = ActivityService.normalizePhone(form.phone());
        Long registration = mapper.registration(a.id(), phone);
        if (registration == null) throw invalid("该手机号未报名本场活动，请核对报名手机号");
        var row = lockAttendanceRegistration(a.id(), registration);
        if (row.selfCheckinBlocked()) throw conflict("请联系现场管理员核实签到");
        if (mapper.checkedInAt(registration) != null) throw conflict("该手机号已完成签到，无需重复提交");
        validateCoordinates(form.latitude(), form.longitude());
        if (distanceMeters(s.latitude(), s.longitude(), form.latitude(), form.longitude()) > s.radiusMeters()) {
            throw invalid("当前位置超出签到范围，请进入会场后重试");
        }
        // 消费凭证与写入签到记录同事务提交，保存失败则一起回滚，允许重试。
        if (mapper.consume(a.id(), hash, time) != 1) throw expired();
        try {
            // SCAN 由数据库触发器在同一事务推进报名版本，兼容回滚到旧应用。
            mapper.record(registration, time);
        } catch (DuplicateKeyException ex) {
            throw conflict("该手机号已完成签到，无需重复提交");
        }
        return new Receipt(time);
    }

    private static ActivityProblem expired() {
        return new ActivityProblem(HttpStatus.GONE, "临时签到凭证已失效，请重新扫码");
    }

    static void validateCoordinates(Double lat, Double lon) {
        if (lat == null || lon == null || !Double.isFinite(lat) || !Double.isFinite(lon)
                || Math.abs(lat) > 90 || Math.abs(lon) > 180) {
            throw invalid("定位信息无效，请检查经纬度或重新获取位置");
        }
    }

    // Haversine 球面距离，四个输入都为十进制度。只用本次提交的坐标，不写入数据库。
    static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double y = Math.sin(Math.toRadians(lat2 - lat1) / 2);
        double x = Math.sin(Math.toRadians(lon2 - lon1) / 2);
        double h = y * y + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * x * x;
        return 2 * 6_371_000 * Math.asin(Math.sqrt(Math.min(1, h)));
    }
}
