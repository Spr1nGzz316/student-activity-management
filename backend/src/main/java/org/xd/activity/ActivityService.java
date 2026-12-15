package org.xd.activity;

import java.net.URI;
import java.time.*;
import java.util.List;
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
    private final ActivityMapper mapper;
    private final ActivityFiles files;
    private final CheckinMapper checkins;

    public ActivityService(ActivityMapper mapper, ActivityFiles files, CheckinMapper checkins) {
        this.mapper = mapper;
        this.files = files;
        this.checkins = checkins;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withNano(0);
    }

    public List<Type> types() {
        return mapper.types();
    }

    @Transactional(readOnly = true)
    public Page search(Search q) {
        if (q.page() < 1) throw invalid("请输入正确的页码");
        if (q.from() != null && q.to() != null && q.from().isAfter(q.to())) {
            throw invalid("开始日期不能晚于结束日期");
        }
        LocalDateTime time = now();
        long total = mapper.count(q, time);
        int page = boundedPage(q.page(), total);
        return new Page(mapper.search(q, time, (page - 1L) * PAGE_SIZE, PAGE_SIZE),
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
        if (requested < 1) throw invalid("请输入正确的页码");
        String term = keyword == null ? "" : keyword.strip();
        if (term.length() > 100) throw invalid("查询内容不能超过 100 个字符");
        Activity activity = find(id);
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

    @Transactional(readOnly = true)
    public Detail detail(long id) {
        return new Detail(find(id), mapper.attachments(id));
    }

    @Transactional
    public Detail create(String username, Form input, List<MultipartFile> additions) {
        Form form = validate(input, null);
        if (mapper.insert(username, form) != 1) {
            throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请重新登录");
        }
        long id = mapper.insertedId();
        files.save(id, form.removeAttachmentIds(), additions);
        return detail(id);
    }

    // 编辑、发布、删除和报名都先锁同一行，锁内再读取当前人数和状态。
    Activity lock(long id) {
        if (mapper.lock(id) == null) throw missing();
        return find(id);
    }

    @Transactional
    public Detail edit(long id, Form input, List<MultipartFile> additions) {
        Activity previous = lock(id);
        Form form = validate(input, previous);
        mapper.update(id, form);
        if (!form.endTime().equals(previous.endTime()) && previous.publishedAt() != null) {
            adjustCheckinEnd(previous, form.endTime());
        }
        files.save(id, form.removeAttachmentIds(), additions);
        return detail(id);
    }

    // 与活动修改共用事务和行锁。保留曾经生效的最早截止时间，延长活动不能自动延长签到。
    private void adjustCheckinEnd(Activity previous, LocalDateTime newEnd) {
        long id = previous.id();
        Checkin.Setting setting = checkins.setting(id);
        if (setting == null || !setting.enabled()) return;
        LocalDateTime limit = newEnd.isBefore(previous.endTime()) ? newEnd : previous.endTime();
        if (!limit.isAfter(now()) || !limit.isAfter(setting.opensAt())) {
            // 停止后扫码和提交均被拦截。手动重新开启时会重新生成二维码。
            checkins.stop(id);
            checkins.revoke(id);
        } else if (limit.isBefore(setting.closesAt())) {
            checkins.shorten(id, limit);
        }
    }

    @Transactional
    public Detail publish(long id, Publication options) {
        Activity row = lock(id);
        if (row.publishedAt() != null) throw conflict("活动已发布，请刷新列表");
        LocalDateTime time = now();
        if (!row.endTime().isAfter(time)) throw invalid("活动已结束，请先调整活动时间");
        LocalDateTime expires = options == null || options.pageExpiresAt() == null
                ? row.endTime() : validTime(options.pageExpiresAt(), "宣传页有效期");
        if (!expires.isAfter(time)) throw invalid("宣传页失效时间必须晚于当前时间");
        validate(new Form(row.name(), row.typeId(), row.description(), row.startTime(),
                row.endTime(), row.location(), row.registrationDeadline(), row.capacity(),
                row.liveUrl(), null, List.of()), row);
        String code = UUID.randomUUID().toString().replace("-", "");
        if (mapper.publish(id, time, code, expires) != 1) throw conflict("活动状态已改变，请刷新列表");
        return detail(id);
    }

    @Transactional
    public void delete(long id) {
        if (mapper.lock(id) == null || mapper.softDelete(id, now()) != 1) throw missing();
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
        String name = required(input.name(), "姓名", 50);
        String college = required(input.college(), "学院", 100);
        String phone = normalizePhone(input.phone());
        Activity row = lock(idFor(code));
        LocalDateTime time = now();
        checkPage(row, time);
        if (!row.registrationDeadline().isAfter(time)) throw conflict("报名已截止");
        if (mapper.registered(row.id(), phone) > 0) throw conflict("该手机号已报名本场活动");
        if (row.registeredCount() >= row.capacity()) throw conflict("报名人数已满");
        try {
            mapper.register(row.id(), new Registration(name, phone, college), time);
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
                f.removeAttachmentIds() == null ? List.of() : f.removeAttachmentIds());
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
