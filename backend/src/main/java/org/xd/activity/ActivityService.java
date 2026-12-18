package org.xd.activity;

import java.net.URI;
import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.xd.activity.Activity.*;
import static org.xd.activity.ActivityProblem.*;

@Service
public class ActivityService {
    private static final int PAGE_SIZE = 8;
    private static final String SEAT = "seat", EDIT = "edit", SAMPLE = "演示样例";
    private static final Registration SEED = new Registration("已报名同学", "13900000001", SAMPLE);
    private static final Set<Registration> RACERS = Set.of(
            new Registration("同学甲", "13900000002", SAMPLE),
            new Registration("同学乙", "13900000003", SAMPLE));
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final ActivityMapper mapper;
    private final ActivityFiles files;
    private final CheckinMapper checkins;

    public ActivityService(ActivityMapper mapper, ActivityFiles files, CheckinMapper checkins) {
        this.mapper = mapper;
        this.files = files;
        this.checkins = checkins;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(SHANGHAI).withNano(0);
    }

    public List<Type> types() {
        return mapper.types();
    }

    @Transactional(readOnly = true)
    public Page search(Search q) { return search(q, null); }

    @Transactional(readOnly = true)
    public Page search(Search q, String owner) {
        if (q.page() < 1) throw invalid("请输入正确的页码");
        if (q.from() != null && q.to() != null && q.from().isAfter(q.to())) {
            throw invalid("开始日期不能晚于结束日期");
        }
        LocalDateTime time = now();
        long total = mapper.count(q, time, owner);
        int page = boundedPage(q.page(), total);
        return new Page(mapper.search(q, time, (page - 1L) * PAGE_SIZE, PAGE_SIZE, owner),
                total, page, PAGE_SIZE);
    }

    private int boundedPage(int requested, long total) {
        return (int) Math.min(requested, Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE));
    }

    @Transactional(readOnly = true)
    public Roster roster(long id, String keyword, int requested) {
        return roster(id, keyword, requested, null);
    }

    @Transactional(readOnly = true)
    public Roster roster(long id, String keyword, int requested, Boolean checkedIn) {
        String term = rosterTerm(keyword, requested);
        return rosterFor(formal(find(id)), term, requested, checkedIn);
    }

    @Transactional(readOnly = true)
    public Roster managedRoster(long id, String owner, String keyword, int requested, Boolean checkedIn) {
        String term = rosterTerm(keyword, requested);
        return rosterFor(managed(find(id), owner), term, requested, checkedIn);
    }

    @Transactional(readOnly = true)
    public Roster demoRoster(String owner, long id, String scenario) {
        return rosterFor(requireDemo(find(id), owner, scenario), "", 1, null);
    }

    private static String rosterTerm(String keyword, int requested) {
        if (requested < 1) throw invalid("请输入正确的页码");
        String term = keyword == null ? "" : keyword.strip();
        if (term.length() > 100) throw invalid("查询内容不能超过 100 个字符");
        return term;
    }

    private Roster rosterFor(Activity activity, String term, int requested, Boolean checkedIn) {
        long id = activity.id();
        if (activity.publishedAt() == null) throw conflict("活动尚未发布");
        String phone = term.replaceAll("[\\s-]", "");
        long total = term.isEmpty() && checkedIn == null ? activity.registeredCount()
                : mapper.countParticipants(id, term, phone, checkedIn);
        int page = boundedPage(requested, total);
        var rows = mapper.participants(id, term, phone, checkedIn, (page - 1L) * PAGE_SIZE, PAGE_SIZE);
        return new Roster(rows, total, page, PAGE_SIZE, activity.registeredCount(), activity.capacity(),
                checkins.checkedInCount(id));
    }

    private Activity find(long id) {
        Activity row = mapper.find(id, now());
        if (row == null) throw missing();
        return row;
    }

    static Activity formal(Activity row) {
        if (row.demoScenario() != null) throw missing();
        return row;
    }

    private Activity requireDemo(Activity row, String owner, String scenario) {
        if (owner == null || scenario == null || !scenario.equals(row.demoScenario())
                || mapper.ownedDemo(owner, row.id(), scenario) == null) throw missing();
        return row;
    }

    private Activity managed(Activity row, String owner) {
        return row.demoScenario() == null ? row : requireDemo(row, owner, row.demoScenario());
    }

    private Detail detailOf(Activity row) {
        return new Detail(row, mapper.attachments(row.id()));
    }

    @Transactional(readOnly = true)
    public Detail detail(long id) {
        return detailOf(formal(find(id)));
    }

    @Transactional(readOnly = true)
    public Detail managedDetail(long id, String owner) {
        return detailOf(managed(find(id), owner));
    }

    @Transactional(readOnly = true)
    public Detail demoDetail(String owner, long id, String scenario) {
        return detailOf(requireDemo(find(id), owner, scenario));
    }

    @Transactional
    public Detail create(String username, Form input, List<MultipartFile> additions) {
        return insert(username, input, additions, null);
    }

    private Detail insert(String owner, Form input, List<MultipartFile> additions, String scenario) {
        Form form = validate(input, null);
        if (mapper.insert(owner, form, scenario) != 1) {
            throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请重新登录");
        }
        long id = mapper.insertedId();
        files.save(id, form.removeAttachmentIds(), additions);
        return detailOf(find(id));
    }

    /** 内部专用。演示标记不从普通表单反序列化，样例资料也不能由浏览器提供。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail createDemo(String owner, String scenario) {
        if (!SEAT.equals(scenario) && !EDIT.equals(scenario)) throw invalid("请选择演示场景");
        boolean seat = SEAT.equals(scenario);
        var types = mapper.types();
        if (types.isEmpty()) throw invalid("暂没有可用活动类型");
        LocalDateTime start = LocalDate.now(SHANGHAI).plusDays(7).atTime(15, 0);
        String title = (seat ? "并发报名演示 " : "多人编辑演示 ") + UUID.randomUUID().toString().substring(0, 8);
        Form form = new Form(title, types.get(0).id(), "课堂演示，所有参与资料均为虚构样例。", start,
                start.plusHours(2), "G324", start.minusHours(3), seat ? 2 : 100, null, null, List.of(), null);
        Detail created = insert(owner, form, List.of(), scenario);
        if (!seat) return created;
        Activity row = created.activity();
        // 即使暂时回滚到不了解该标记的旧版本，也不存在可向外分发的报名链接。
        var published = publishLocked(row, new Publication(start.plusHours(3), row.version()), null);
        registerLocked(published.activity(), validateRegistration(SEED));
        return detailOf(find(row.id()));
    }

    // 编辑、发布、删除和报名都先锁同一行，锁内再读取当前人数和状态。
    Activity lock(long id) {
        if (mapper.lock(id) == null) throw missing();
        return find(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail edit(long id, Form input, List<MultipartFile> additions) {
        long version = requireVersion(input.version(), 1);
        return editLocked(formal(lock(id)), input, additions, version);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail editDemo(String owner, long id, Form input) {
        long version = requireVersion(input.version(), 1);
        Activity row = requireDemo(lock(id), owner, EDIT);
        // 仅允许本场双会话演示所需的两个字段；不切换标记、不写附件或公开地址。
        var scope = new Form(row.name(), row.typeId(), row.description(), row.startTime(), row.endTime(),
                input.location(), row.registrationDeadline(), input.capacity(), row.liveUrl(), row.pageExpiresAt(),
                List.of(), version);
        return editLocked(row, scope, List.of(), version);
    }

    private Detail editLocked(Activity previous, Form input, List<MultipartFile> additions, long version) {
        long id = previous.id();
        if (previous.version() != version) throw activityVersion();
        Form form = validate(input, previous);
        if (mapper.update(id, form) != 1) throw activityVersion();
        if (previous.publishedAt() != null && (!form.startTime().equals(previous.startTime())
                || !form.endTime().equals(previous.endTime()))) {
            adjustCheckinSchedule(previous, form.endTime());
        }
        files.save(id, form.removeAttachmentIds(), additions);
        return detailOf(find(id));
    }

    // 与活动修改共用事务和行锁。保留最早有效截止时间，活动延期不会自动延长签到。
    private void adjustCheckinSchedule(Activity previous, LocalDateTime newEnd) {
        long id = previous.id();
        Checkin.Setting setting = checkins.setting(id);
        if (setting == null) return;
        LocalDateTime end = setting.closesAt();
        boolean enabled = setting.enabled();
        if (enabled) {
            LocalDateTime limit = newEnd.isBefore(previous.endTime()) ? newEnd : previous.endTime();
            if (!limit.isAfter(now()) || !limit.isAfter(setting.opensAt())) {
                // 不写入非法时间窗口；恢复活动后仍需管理员明确开启签到。
                enabled = false;
            } else if (limit.isBefore(end)) {
                end = limit;
            }
        }
        if (checkins.reschedule(id, setting.version(), end, enabled) != 1) throw checkinVersion();
        checkins.revoke(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail publish(long id, Publication options) {
        requireVersion(options == null ? null : options.version(), 1);
        return publishLocked(formal(lock(id)), options, UUID.randomUUID().toString().replace("-", ""));
    }

    private Detail publishLocked(Activity row, Publication options, String code) {
        long version = options.version();
        if (row.version() != version) throw activityVersion();
        if (row.publishedAt() != null) throw conflict("活动已发布，请刷新列表");
        LocalDateTime time = now();
        if (!row.endTime().isAfter(time)) throw invalid("活动已结束，请先调整活动时间");
        LocalDateTime expires = options.pageExpiresAt() == null
                ? row.endTime() : validTime(options.pageExpiresAt(), "宣传页有效期");
        if (!expires.isAfter(time)) throw invalid("宣传页失效时间必须晚于当前时间");
        validate(new Form(row.name(), row.typeId(), row.description(), row.startTime(),
                row.endTime(), row.location(), row.registrationDeadline(), row.capacity(),
                row.liveUrl(), null, List.of(), version), row);
        if (mapper.publish(row.id(), time, code, expires, version) != 1) throw activityVersion();
        return detailOf(find(row.id()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id, Long expected) {
        long version = requireVersion(expected, 1);
        deleteLocked(formal(lock(id)), version);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteDemo(String owner, long id, String scenario, long version) {
        deleteLocked(requireDemo(lock(id), owner, scenario), requireVersion(version, 1));
    }

    private void deleteLocked(Activity previous, long version) {
        long id = previous.id();
        if (previous.version() != version || mapper.softDelete(id, now(), version) != 1) throw activityVersion();
        checkins.revoke(id);
    }

    long idFor(String code) {
        if (!code.matches("[0-9a-f]{32}")) throw missing();
        Long id = mapper.publicId(code);
        if (id == null) throw missing();
        return id;
    }

    private void checkPage(Activity row, LocalDateTime time) {
        if (row.publishedAt() == null) throw missing();
        if (row.pageExpiresAt() != null && !row.pageExpiresAt().isAfter(time)) {
            throw new ActivityProblem(HttpStatus.GONE, "活动宣传页已失效");
        }
    }

    @Transactional(readOnly = true)
    public Detail publicDetail(String code) {
        Detail detail = detail(idFor(code));
        checkPage(detail.activity(), now());
        return detail;
    }

    // 通过公开码查到 ID 时可能还有其他人正在报名，等待行锁后必须看到最新提交。
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void register(String code, Registration input) {
        Registration clean = validateRegistration(input);
        registerLocked(formal(lock(idFor(code))), clean);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void registerDemo(String owner, long id, Registration input) {
        Activity row = requireDemo(lock(id), owner, SEAT);
        if (input == null || !RACERS.contains(input)) throw invalid("只能使用本轮虚构报名资料");
        registerLocked(row, validateRegistration(input));
    }

    private static Registration validateRegistration(Registration input) {
        String name = required(input.name(), "姓名", 50);
        String college = required(input.college(), "学院", 100);
        String phone = normalizePhone(input.phone());
        return new Registration(name, phone, college);
    }

    private void registerLocked(Activity row, Registration input) {
        String phone = input.phone();
        LocalDateTime time = now();
        checkPage(row, time);
        if (!row.registrationDeadline().isAfter(time)) throw conflict("报名已截止");
        if (mapper.registered(row.id(), phone) > 0) throw conflict("该手机号已报名本场活动");
        if (row.registeredCount() >= row.capacity()) throw conflict("报名人数已满");
        try {
            mapper.register(row.id(), input, time);
        } catch (DuplicateKeyException ex) {
            throw conflict("该手机号已报名本场活动");
        }
    }

    private Form validate(Form f, Activity previous) {
        String name = required(f.name(), "活动名称", 100);
        if (f.typeId() == null || mapper.typeExists(f.typeId()) == 0) throw invalid("请选择活动类型");
        String description = required(f.description(), "活动简介", 10000);
        String location = required(f.location(), "活动地点", 200);
        LocalDateTime start = validTime(f.startTime(), "开始时间");
        LocalDateTime end = validTime(f.endTime(), "结束时间");
        LocalDateTime deadline = validTime(f.registrationDeadline(), "报名截止时间");
        if (!end.isAfter(start)) throw invalid("结束时间必须晚于开始时间");
        if (deadline.isAfter(start)) throw invalid("报名截止时间不能晚于活动开始时间");
        if (f.capacity() == null || f.capacity() <= 0) throw invalid("人数上限必须为正整数");
        if (previous != null && f.capacity() < previous.registeredCount()) {
            throw conflict("人数上限不能低于已报名的 " + previous.registeredCount() + " 人");
        }
        String liveUrl = validateLiveUrl(f.liveUrl());
        LocalDateTime expires = null;
        if (previous != null && previous.publishedAt() != null) {
            expires = f.pageExpiresAt() == null ? previous.pageExpiresAt()
                    : validTime(f.pageExpiresAt(), "宣传页有效期");
            if (expires != null && !expires.equals(previous.pageExpiresAt()) && !expires.isAfter(now())) {
                throw invalid("新的宣传页失效时间必须晚于当前时间");
            }
        }
        return new Form(name, f.typeId(), description, start, end, location, deadline,
                f.capacity(), liveUrl, expires,
                f.removeAttachmentIds() == null ? List.of() : f.removeAttachmentIds(), f.version());
    }

    static String normalizePhone(String input) {
        String phone = required(input, "手机号", 20).replaceAll("[\\s-]", "");
        if (!phone.matches("1[3-9][0-9]{9}")) throw invalid("请输入正确的 11 位手机号");
        return phone;
    }

    static String required(String input, String field, int limit) {
        if (input == null || input.isBlank()) throw invalid("请填写" + field);
        String value = input.strip();
        if (value.length() > limit) throw invalid(field + "不能超过 " + limit + " 个字符");
        return value;
    }

    static LocalDateTime validTime(LocalDateTime time, String field) {
        if (time == null || time.getYear() < 1000 || time.getYear() > 9999) {
            throw invalid("请检查" + field);
        }
        return time.withNano(0);
    }

    static String validateLiveUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String url = required(raw, "直播链接", 500);
        try {
            URI uri = URI.create(url);
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null && uri.getPort() <= 65535) {
                return url;
            }
        } catch (IllegalArgumentException ignored) {
            // 将链接解析错误统一转换为表单提示。
        }
        throw invalid("请填写以 https:// 或 http:// 开头的有效直播链接");
    }
}
