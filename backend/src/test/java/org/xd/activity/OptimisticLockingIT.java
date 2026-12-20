package org.xd.activity;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.xd.activity.Activity.*;
import org.xd.activity.Checkin.*;
import tools.jackson.databind.json.JsonMapper;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 使用明确初始化的隔离 MySQL。并发测试不包裹在外层测试事务，确保各请求能真实提交。 */
@SpringBootTest
class OptimisticLockingIT {
    @Autowired ActivityService activities;
    @Autowired CheckinService checkin;
    @Autowired JdbcTemplate jdbc;
    @Autowired ActivityController activityController;
    @Autowired CheckinController checkinController;
    private MockMvc web;
    private final Set<Long> own = new HashSet<>();
    private final LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withNano(0);
    private static final String ACT = "ACTIVITY_VERSION_CONFLICT", SET = "CHECKIN_VERSION_CONFLICT";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @BeforeEach void routes() {
        web = MockMvcBuilders.standaloneSetup(activityController, checkinController)
                .setControllerAdvice(new ActivityErrors()).build();
    }

    @AfterEach void cleanup() {
        for (long id : own) {
            try { activities.delete(id, read(id).version()); }
            catch (ActivityProblem ex) { if (ex.status.value() != 404) throw ex; }
        }
    }

    private Activity create() {
        LocalDateTime start = now.plusMinutes(15);
        var form = new Form("版本验收 " + UUID.randomUUID().toString().substring(0, 8),
                activities.types().get(0).id(), "乐观锁验收", start, now.plusHours(3), "G324",
                start.minusMinutes(1), 100, null, null, List.of(), null);
        var a = activities.create("admin", form, List.of()).activity();
        own.add(a.id());
        return a;
    }

    private Activity publish(Activity a) {
        return activities.publish(a.id(), new Publication(null, a.version())).activity();
    }

    private Activity read(long id) { return activities.detail(id).activity(); }

    private static Form edit(Activity a, String location, int capacity, Long version) {
        return new Form(a.name(), a.typeId(), a.description(), a.startTime(), a.endTime(), location,
                a.registrationDeadline(), capacity, a.liveUrl(), a.pageExpiresAt(), List.of(), version);
    }

    private static Form withAttachments(Form f, List<Long> removed) {
        return new Form(f.name(), f.typeId(), f.description(), f.startTime(), f.endTime(), f.location(),
                f.registrationDeadline(), f.capacity(), f.liveUrl(), f.pageExpiresAt(), removed, f.version());
    }

    private Form reschedule(Activity a) {
        return new Form(a.name(), a.typeId(), a.description(), a.startTime().plusMinutes(1), now.plusMinutes(45),
                a.location(), a.registrationDeadline(), a.capacity(), a.liveUrl(), a.pageExpiresAt(),
                List.of(), a.version());
    }

    private SettingForm options(Dashboard current, int radius) {
        return new SettingForm(now.minusMinutes(1), now.plusHours(1), 34d, 108d, radius, 120,
                current.settingVersion(), current.activityVersion());
    }

    private void conflict(String code, Runnable request) {
        var ex = assertThrows(ActivityProblem.class, request::run);
        assertEquals(409, ex.status.value());
        assertEquals(code, ex.code);
    }

    private void reject(int status, Runnable request) {
        var ex = assertThrows(ActivityProblem.class, request::run);
        assertEquals(status, ex.status.value());
    }

    private record Outcome<T>(T value, ActivityProblem error) {}

    private static <T> List<Outcome<T>> together(Supplier<T> a, Supplier<T> b) throws Exception {
        var workers = Executors.newFixedThreadPool(2);
        var barrier = new CyclicBarrier(2);
        try {
            List<Future<Outcome<T>>> calls = new ArrayList<>();
            for (Supplier<T> action : List.of(a, b)) {
                calls.add(workers.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try { return new Outcome<>(action.get(), null); }
                    catch (ActivityProblem ex) { return new Outcome<>(null, ex); }
                }));
            }
            return List.of(calls.get(0).get(15, TimeUnit.SECONDS), calls.get(1).get(15, TimeUnit.SECONDS));
        } finally {
            workers.shutdownNow();
        }
    }

    private static <T> T onlyWinner(List<Outcome<T>> pair, String code) {
        var winners = pair.stream().filter(o -> o.error() == null).toList();
        var rejected = pair.stream().map(Outcome::error).filter(Objects::nonNull).toList();
        assertEquals(1, winners.size());
        assertEquals(1, rejected.size());
        assertEquals(409, rejected.get(0).status.value());
        assertEquals(code, rejected.get(0).code);
        return winners.get(0).value();
    }

    @Test void ordinaryEnrollmentDoesNotOversellTheLastSeat() throws Exception {
        var draft = create();
        var twoSeats = activities.edit(draft.id(), edit(draft, draft.location(), 2, draft.version()),
                List.of()).activity();
        var open = publish(twoSeats);
        var seed = new Registration("Existing participant", "13900002101", "Test department");
        var left = new Registration("Candidate A", "13900002102", "Test department");
        var right = new Registration("Candidate B", "13900002103", "Test department");
        activities.register(open.publicCode(), seed);

        var winner = onlyWinner(together(() -> enroll(open, left), () -> enroll(open, right)), null);
        var roster = activities.roster(open.id(), "", 1);
        assertEquals(2, roster.registeredCount());
        assertEquals(2, roster.total());
        assertEquals(2, roster.capacity());
        assertEquals(Set.of(seed.name(), winner.name()),
                Set.copyOf(roster.items().stream().map(Participant::name).toList()));
        assertEquals(open.version(), read(open.id()).version());
        assertEquals(2, activities.publicDetail(open.publicCode()).activity().registeredCount());
    }

    private Registration enroll(Activity activity, Registration entry) {
        activities.register(activity.publicCode(), entry);
        return entry;
    }

    @Test void sameActivityVersionAcceptsExactlyOneEditAndDeliberateMerge() throws Exception {
        var initial = create();
        var a = edit(initial, "G328", 100, initial.version());
        var b = edit(initial, "G324", 200, initial.version());
        var winner = onlyWinner(together(() -> activities.edit(initial.id(), a, List.of()).activity(),
                () -> activities.edit(initial.id(), b, List.of()).activity()), ACT);
        assertEquals(initial.version() + 1, winner.version());
        assertEquals(winner, read(initial.id()));
        assertTrue(("G328".equals(winner.location()) && winner.capacity() == 100)
                || ("G324".equals(winner.location()) && winner.capacity() == 200));
        // Even an explicit retry of a stale form must not overwrite the committed winner.
        conflict(ACT, () -> activities.edit(initial.id(), a, List.of()));
        assertEquals(winner, read(initial.id()));
        var latest = read(initial.id());
        var merged = activities.edit(initial.id(), edit(latest, "G328", 200, latest.version()), List.of()).activity();
        assertEquals("G328", merged.location());
        assertEquals(200, merged.capacity());
        assertEquals(initial.version() + 2, merged.version());
    }

    @Test void missingAndStaleVersionsCannotAffectAttachmentsOrActivity() throws Exception {
        var a = create();
        var file = new MockMultipartFile("attachments", "baseline.pdf", "application/pdf", "%PDF-1.4\n".getBytes(UTF_8));
        var path = "/api/activities/" + a.id();
        var initial = activities.edit(a.id(), edit(a, "G328", 100, a.version()), List.of(file));
        long originalFile = initial.attachments().get(0).id();
        var removeStale = withAttachments(edit(a, "G999", 25, a.version()), List.of(originalFile));
        var removeNoVersion = withAttachments(edit(a, "G999", 25, null), List.of(originalFile));
        var upload = new MockMultipartFile("attachments", "must-not-upload.pdf", "application/pdf", "%PDF-1.4\n".getBytes(UTF_8));
        web.perform(put(path).contentType(APPLICATION_JSON).content(JSON.writeValueAsBytes(removeNoVersion)))
                .andExpect(status().isBadRequest());
        web.perform(put(path).contentType(APPLICATION_JSON).content(JSON.writeValueAsBytes(removeStale)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(ACT));
        web.perform(multipart(PUT, path).file(part(removeNoVersion)).file(upload))
                .andExpect(status().isBadRequest());
        web.perform(multipart(PUT, path).file(part(removeStale)).file(upload))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(ACT));
        assertEquals(initial, activities.detail(a.id()));
        web.perform(get(path + "/attachments/" + originalFile).principal(() -> "admin")).andExpect(status().isOk());
        var approved = withAttachments(edit(initial.activity(), "G329", 100, initial.activity().version()), List.of(originalFile));
        web.perform(multipart(PUT, path).file(part(approved)).file(upload))
                .andExpect(status().isOk()).andExpect(jsonPath("$.activity.version").value(initial.activity().version() + 1))
                .andExpect(jsonPath("$.attachments[0].name").value("must-not-upload.pdf"));
        web.perform(get(path + "/attachments/" + originalFile).principal(() -> "admin")).andExpect(status().isNotFound());
    }

    private static MockMultipartFile part(Form form) {
        return new MockMultipartFile("activity", "", "application/json", JSON.writeValueAsBytes(form));
    }

    @Test void publishAndDeleteAdvanceActivityVersionAndRejectOldForms() {
        var a = create();
        reject(400, () -> activities.publish(a.id(), null));
        reject(400, () -> activities.delete(a.id(), null));
        var p = publish(a);
        assertEquals(a.version() + 1, p.version());
        conflict(ACT, () -> activities.publish(p.id(), new Publication(null, a.version())));
        conflict(ACT, () -> activities.edit(p.id(), edit(a, "old", 100, a.version()), List.of()));
        conflict(ACT, () -> activities.delete(p.id(), a.version()));
        var code = p.publicCode();
        activities.register(code, new Registration("容量验证", "13900000001", "测试"));
        assertEquals(p.version(), read(p.id()).version());
        activities.delete(p.id(), p.version());
        reject(404, () -> read(p.id()));
        assertEquals(p.version() + 1, jdbc.queryForObject("SELECT version FROM activity WHERE id=?", Long.class, p.id()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM registration WHERE activity_id=?", Integer.class, p.id()));
    }

    @Test void twoFirstCheckinSavesCannotUpsertOverEachOther() throws Exception {
        var a = publish(create());
        var pre = checkin.dashboard(a.id());
        assertNull(pre.setting());
        assertEquals(0, pre.settingVersion());
        assertEquals(a.version(), pre.activityVersion());
        var winner = onlyWinner(together(() -> checkin.enable(a.id(), options(pre, 100)),
                () -> checkin.enable(a.id(), options(pre, 200))), SET);
        assertEquals(1, winner.settingVersion());
        assertEquals(1, winner.setting().version());
        assertEquals(winner.setting(), checkin.dashboard(a.id()).setting());
        assertEquals(a.version(), read(a.id()).version());
    }

    @Test void oldSettingsAndStopsCannotOverwriteOrRevokeCurrentCredentials() throws Exception {
        var a = publish(create());
        String first = "13900000002", second = "13900000003";
        activities.register(a.publicCode(), new Registration("测试甲", first, "测试"));
        activities.register(a.publicCode(), new Registration("测试乙", second, "测试"));
        var pre = checkin.dashboard(a.id());
        var open = checkin.enable(a.id(), options(pre, 100));
        var draft = options(open, 300);
        var stop = new SettingVersion(open.settingVersion(), open.activityVersion());
        var stopped = checkin.stop(a.id(), stop);
        assertEquals(State.STOPPED, stopped.state());
        assertEquals(open.settingVersion()+1, stopped.settingVersion());
        conflict(SET, () -> checkin.enable(a.id(), draft));
        conflict(SET, () -> checkin.stop(a.id(), stop));
        var reopened = checkin.enable(a.id(), options(stopped, 200));
        assertEquals(stopped.settingVersion()+1, reopened.settingVersion());
        var pass = scan(reopened, "real-dedicated-test");
        String path = "/api/activities/" + a.id() + "/checkin";
        web.perform(put(path).contentType(APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(new SettingForm(now, now.plusMinutes(30), 34d, 108d, 100, 30, null, a.version()))))
                .andExpect(status().isBadRequest());
        web.perform(put(path).contentType(APPLICATION_JSON).content(JSON.writeValueAsBytes(draft)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(SET));
        web.perform(post(path + "/stop").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        conflict(SET, () -> checkin.stop(a.id(), stop));
        assertEquals(reopened.qr(), checkin.dashboard(a.id()).qr());
        assertEquals(reopened.settingVersion(), checkin.dashboard(a.id()).settingVersion());
        activities.roster(a.id(), "", 1);
        checkin.submit(a.publicCode(), new Submission(pass.token(), first, 34d, 108d), "real-dedicated-test");
        assertEquals(reopened.settingVersion(), checkin.dashboard(a.id()).settingVersion());
    }

    private Pass scan(Dashboard d, String session) {
        return checkin.scan(d.publicCode(), new Scan(d.qr().code()), session);
    }

    @Test void rescheduleInvalidatesConfiguredAndUnconfiguredDraftsAndOldPasses() {
        var a = publish(create());
        var unconfigured = checkin.dashboard(a.id());
        var shifted = activities.edit(a.id(), reschedule(a), List.of()).activity();
        conflict(SET, () -> checkin.enable(a.id(), options(unconfigured, 100)));
        var fresh = checkin.dashboard(a.id());
        assertEquals(0, fresh.settingVersion());
        assertEquals(shifted.version(), fresh.activityVersion());
        var settings = checkin.enable(a.id(), new SettingForm(now.minusMinutes(1), now.plusMinutes(30), 34d,
                108d, 100, 120, fresh.settingVersion(), fresh.activityVersion()));
        var pass = scan(settings, "reschedule");
        var shorter = new Form(shifted.name(), shifted.typeId(), shifted.description(), shifted.startTime(),
                now.plusMinutes(25), shifted.location(), shifted.registrationDeadline(), shifted.capacity(), null,
                shifted.pageExpiresAt(), List.of(), shifted.version());
        activities.edit(a.id(), shorter, List.of());
        // 未轮询也不能继续使用旧二维码。
        reject(410, () -> scan(settings, "reschedule"));
        reject(410, () -> checkin.submit(a.publicCode(), new Submission(pass.token(), "13900000004",34d,108d), "reschedule"));
        var changed = checkin.dashboard(a.id());
        assertEquals(settings.settingVersion()+1, changed.settingVersion());
        assertEquals(now.plusMinutes(25), changed.setting().closesAt());
        assertNotEquals(settings.qr().code(), changed.qr().code());
        conflict(SET, () -> checkin.enable(a.id(), options(settings, 200)));
    }

    @Test void failedAttachmentValidationRollsBackActivityAndLinkedCheckinChanges() {
        var a = publish(create());
        var open = checkin.enable(a.id(), options(checkin.dashboard(a.id()), 100));
        String phone = "13900000006";
        activities.register(a.publicCode(), new Registration("测试样例", phone, "测试"));
        var old = scan(open, "rollback");
        var invalidFile = new MockMultipartFile("attachments", "bad.pdf", "application/pdf", "not a PDF".getBytes(UTF_8));
        reject(400, () -> activities.edit(a.id(), reschedule(a), List.of(invalidFile)));
        assertEquals(a.version(), read(a.id()).version());
        assertEquals(a.endTime(), read(a.id()).endTime());
        assertEquals(open.setting(), checkin.dashboard(a.id()).setting());
        assertEquals(open.qr(), checkin.dashboard(a.id()).qr());
        checkin.submit(a.publicCode(), new Submission(old.token(), phone, 34d,108d), "rollback");
    }
}
