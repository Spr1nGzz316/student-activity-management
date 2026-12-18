package org.xd.activity;

import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import static org.xd.activity.DemoApi.*;
import static org.xd.activity.ActivityProblem.conflict;

/**
 * 每个后台账号持有一份独立实验。一次只允许一个操作，GET 可以随时读取不可变快照。
 * 持久化的是轮次、受限的活动 ID 和可投屏证据，不存密码、公开码、手机号或会话。
 */
final class DemoRound {
    static final String SEED = "已报名同学", A = "同学甲", B = "同学乙";
    private static final String ACTIVITIES = "/api/activities";
    private static final Set<String> BUSY = Set.of("preparing", "racing", "verifying");
    private static final int MAX_EVENTS = 24;
    record Racer(String name, String status, Integer code, Double ms, boolean empty, boolean full, String reason) {}
    record Event(String at, String step, String message) {}
    record Roster(long count, long capacity, long listCount, long listCapacity, long total, List<String> names) {
        boolean matches(int size) {
            return count == size && capacity == 2 && listCount == size && listCapacity == 2
                    && total == size && names.size() == size && names.contains(SEED);
        }
    }
    record State(String roundId, String phase, String title, Roster baseline, Roster roster, List<Racer> racers,
                 List<Event> events, String error, String cleanup, Boolean passed) {}
    private record Saved(long activityId, boolean createPending, State state) {}

    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayDeque<Long> writes = new ArrayDeque<>(), reads = new ArrayDeque<>();
    private final Path file;
    private final DemoApi api;
    private long activityId;
    private boolean createPending;
    private String roundId = "", phase = "idle", error = "", cleanup = "";
    private Roster baseline, roster;
    private Boolean passed;
    private List<Racer> racers = pending("待准备");
    private final List<Event> events = new ArrayList<>();
    private volatile State visible;

    DemoRound(DemoApi api, Path file) {
        this.api = api;
        this.file = file;
        restore();
        visible = snapshot();
    }

    private static List<Racer> pending(String status) {
        return List.of(new Racer(A, status, null, null, false, false, ""),
                new Racer(B, status, null, null, false, false, ""));
    }

    private String title() {
        return roundId.isEmpty() ? "" : "校园摄影分享会 · 并发演示 " + roundId.substring(0, 8);
    }

    private String marker() { return "仅用于最后一个名额演示：" + roundId; }
    private String path() { return ACTIVITIES + "/" + activityId; }

    private List<Activity.Registration> people() {
        // 固定生成本轮专属的样例资料，方便重启后按脱敏手机号交叉验证名单。
        String suffix = String.format(Locale.ROOT, "%04d", Math.floorMod(roundId.hashCode(), 10000));
        var result = new ArrayList<Activity.Registration>();
        for (String name : List.of(SEED, A, B)) {
            result.add(new Activity.Registration(name, "139000" + suffix + (result.size() + 1), "演示样例"));
        }
        return result;
    }

    private State snapshot() {
        return new State(roundId, phase, title(), baseline, roster, racers, List.copyOf(events), error, cleanup, passed);
    }

    State state() { return visible; }

    private static ActivityProblem unavailable() {
        return new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "演示快照不可用，请检查独立存储");
    }

    private void restore() {
        if (file == null || Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65_536) throw unavailable();
            Saved saved = JSON.readValue(Files.readAllBytes(file), Saved.class);
            State s = saved.state();
            roundId = UUID.fromString(s.roundId()).toString();
            if (!title().equals(s.title()) || saved.activityId() < 0) throw unavailable();
            activityId = saved.activityId();
            createPending = saved.createPending();
            phase = s.phase(); error = s.error(); cleanup = s.cleanup();
            baseline = s.baseline(); roster = s.roster(); passed = s.passed();
            racers = List.copyOf(s.racers()); events.addAll(s.events());
            if (BUSY.contains(phase)) {
                // 服务重启后不能重放报名。允许管理员回读名单并主动结束。
                error = "演示中断，未自动重新提交，请核对本轮名单";
                phase = "failed"; passed = false;
                event("verify", error);
            }
        } catch (IOException | RuntimeException e) {
            throw unavailable();
        }
    }

    private void checkpoint() {
        State value = snapshot();
        if (file != null) {
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            try {
                byte[] bytes = JSON.writeValueAsBytes(new Saved(activityId, createPending, value));
                Files.write(temp, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) {
                throw unavailable();
            }
        }
        visible = value;
    }

    private void event(String step, String message) {
        add(new Event(Instant.now().toString(), step, message));
    }

    private void add(Event event) {
        // 清理重试只保留最后一次失败，不能挤掉关键的报名证据。
        if ("end".equals(event.step()) && !events.isEmpty() && "end".equals(events.get(events.size() - 1).step()))
            events.remove(events.size() - 1);
        if (events.size() < MAX_EVENTS) events.add(event);
    }

    private static void rate(ArrayDeque<Long> entries, int limit) {
        long now = System.nanoTime();
        while (!entries.isEmpty() && now - entries.peekFirst() >= 60_000_000_000L) entries.removeFirst();
        if (entries.size() >= limit)
            throw new ActivityProblem(HttpStatus.TOO_MANY_REQUESTS, "操作较频繁，请稍后再试");
        entries.addLast(now);
    }

    State run(String action, String expected) {
        if (!lock.tryLock()) throw conflict("另一窗口正在操作，请稍后刷新");
        try {
            if (!roundId.equals(expected)) throw conflict("演示轮次已更新，请刷新后再操作");
            if ("race".equals(action) && !"ready".equals(phase)) throw conflict("本轮不可重复提交");
            if (("end".equals(action) || "roster".equals(action))
                    && ("idle".equals(phase) || "ended".equals(phase))) throw conflict("本轮没有进行中的演示活动");
            if ("roster".equals(action)) {
                rate(reads, 30);
                return refresh();
            }
            rate(writes, 24);
            if ("end".equals(action) || ("prepare".equals(action) && !roundId.isEmpty() && !"ended".equals(phase))) {
                finish();
                if ("end".equals(action) || !"ended".equals(phase)) return visible;
            }
            try {
                if ("prepare".equals(action)) prepare();
                else if ("race".equals(action)) race();
                else throw ActivityProblem.invalid("操作无效");
            } catch (ActivityProblem e) {
                throw e;
            } catch (RuntimeException e) {
                error = safe(e);
                passed = false;
                String failedStep = switch (phase) {
                    case "preparing" -> activityId == 0 ? "prepare" : "seed";
                    case "racing" -> "race";
                    default -> "verify";
                };
                phase = "failed";
                event(failedStep, error);
            }
            checkpoint();
            return visible;
        } finally {
            lock.unlock();
        }
    }

    private static String safe(RuntimeException e) {
        return e instanceof Failure ? e.getMessage() : "演示实例未返回可核验的结果";
    }

    private void prepare() {
        roundId = UUID.randomUUID().toString();
        phase = "preparing"; activityId = 0; createPending = false;
        baseline = null; roster = null; passed = null; error = ""; cleanup = "";
        racers = pending("准备中"); events.clear();
        checkpoint();
        try (var admin = api.admin()) {
            JsonNode types = admin.get(ACTIVITIES + "/types", "读取活动类型");
            long typeId = types.path(0).path("id").asLong(0);
            if (typeId <= 0) throw new Failure("演示实例尚无活动类型");
            String day = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(7).toString();
            var form = Map.of("name", title(), "typeId", typeId, "description", marker(), "capacity", 2,
                    "location", "演示展厅", "startTime", day + "T15:00:00", "endTime", day + "T17:00:00",
                    "registrationDeadline", day + "T12:00:00");
            createPending = true;
            checkpoint();
            JsonNode created = admin.create(ACTIVITIES, form, "创建活动", 201);
            if (!owned(created)) throw new Failure("创建活动的轮次标记不符");
            activityId = created.path("id").asLong(0);
            createPending = false;
            checkpoint();
            JsonNode activity = admin.create(path() + "/publish", Map.of("pageExpiresAt", day + "T18:00:00", "version", version(created)),
                    "发布活动", 200);
            String code = publicCode(activity);
            event("prepare", "已在独立演示区创建并发布活动，容量 2 人");
            checkpoint();
            api.seed(code, people().get(0));
            roster = readRoster(admin, detail(admin));
            baseline = roster;
            if (!baseline.matches(1)) throw new Failure("预报名后人数或名单不符");
            phase = "ready";
            racers = pending("等待提交");
            event("seed", "已报名同学报名成功，管理接口核对 1/2，剩余 1 个名额");
        }
    }

    private boolean owned(JsonNode activity) {
        long id = activity.path("id").asLong(-1);
        return id > 0 && (activityId == 0 || activityId == id)
                && title().equals(activity.path("name").asString(""))
                && marker().equals(activity.path("description").asString(""));
    }

    static long version(JsonNode activity) {
        long n = activity.path("version").asLong(0);
        if (n <= 0) throw new Failure("演示实例未返回活动版本");
        return n;
    }

    private String publicCode(JsonNode activity) {
        String code = activity.path("publicCode").asString("");
        if (!owned(activity) || !code.matches("[a-f0-9]{32}")) throw new Failure("未确认本轮活动及报名入口");
        return code;
    }

    private JsonNode detail(DemoApi.Session admin) {
        if (activityId == 0) throw new Failure("尚未取得本轮活动");
        JsonNode activity = admin.get(path(), "回读本轮活动").path("activity");
        if (!owned(activity)) throw new Failure("活动标记不符，已停止操作");
        return activity;
    }

    private Roster readRoster(DemoApi.Session admin, JsonNode activity) {
        JsonNode list = admin.get(path() + "/registrations", "回读报名名单");
        if (!list.path("items").isArray()) throw new Failure("未收到可核验的报名名单");
        var names = new ArrayList<String>();
        var known = people();
        for (var item : list.path("items")) {
            String name = item.path("name").asString("");
            String masked = item.path("maskedPhone").asString("");
            String college = item.path("college").asString("");
            boolean match = known.stream().anyMatch(p -> p.name().equals(name) && p.college().equals(college)
                    && masked.equals("139****" + p.phone().substring(7)));
            names.add(match ? name : "非本轮人员（已隐藏）");
        }
        return new Roster(activity.path("registeredCount").asLong(-1), activity.path("capacity").asLong(-1),
                list.path("registeredCount").asLong(-1), list.path("capacity").asLong(-1),
                list.path("total").asLong(-1), List.copyOf(names));
    }

    static boolean valid(Roster before, Roster after, List<Racer> racers) {
        if (before == null || !before.matches(1) || after == null || !after.matches(2)
                || racers.size() != 2 || !A.equals(racers.get(0).name()) || !B.equals(racers.get(1).name())) return false;
        int successes = 0, full = 0;
        for (Racer r : racers) {
            if (Integer.valueOf(201).equals(r.code()) && r.empty() && after.names().contains(r.name())) successes++;
            if (Integer.valueOf(409).equals(r.code()) && r.full() && !r.empty() && "报名人数已满".equals(r.reason())
                    && !after.names().contains(r.name())) full++;
        }
        return successes == 1 && full == 1;
    }

    private void race() {
        phase = "racing";
        racers = pending("获取独立会话");
        checkpoint();
        try (var admin = api.admin()) {
            JsonNode activity = detail(admin);
            String code = publicCode(activity);
            roster = readRoster(admin, activity);
            if (!roster.matches(1)) throw new Failure("提交前人数或名单已变化，未发送报名请求");
            var results = api.race(code, people(), () -> {
                racers = pending("正在提交");
                event("race", "两个独立报名会话已就绪，同时提交甲、乙两份报名");
                visible = snapshot();
            });
            racers = results.stream().map(Result::racer).toList();
            results.stream().sorted(Comparator.comparing(r -> Instant.parse(r.at()))).forEach(result -> {
                Racer r = result.racer();
                String http = r.code() == null ? "未取得状态码" : "HTTP " + r.code();
                add(new Event(result.at(), "response", r.name() + "：" + http + " · " + r.status() + " · " + r.ms() + " ms"));
            });
            phase = "verifying";
            roster = null;
            checkpoint();
            roster = readRoster(admin, detail(admin));
            passed = valid(baseline, roster, racers);
            phase = passed ? "passed" : "failed";
            error = passed ? "" : "报名响应与管理接口名单未同时满足验收条件";
            event("verify", passed ? "管理接口确认 2/2，原参与者和唯一成功者在名单中，剩余 0 个名额" : error);
        }
    }

    private State refresh() {
        try (var admin = api.admin()) {
            Roster fresh = readRoster(admin, detail(admin));
            // GET 只展示即时回读结果，不能改写提交时的证据或推进轮次。
            boolean mismatch = ("ready".equals(phase) && !fresh.matches(1))
                    || (Boolean.TRUE.equals(passed) && !valid(baseline, fresh, racers));
            return new State(roundId, mismatch ? "failed" : phase, title(), baseline, fresh, racers,
                    List.copyOf(events), mismatch ? "管理接口最新名单与本轮记录不符" : error,
                    cleanup, mismatch ? Boolean.FALSE : passed);
        } catch (RuntimeException e) {
            throw new ActivityProblem(HttpStatus.BAD_GATEWAY, safe(e));
        }
    }

    private void finish() {
        try {
            if (activityId != 0 || createPending) {
                try (var admin = api.admin()) {
                    if (createPending) {
                        // 若创建成功但响应丢失，仅凭完整 UUID 标记与标题唯一匹配才接管并清理。
                        var found = admin.get(ACTIVITIES + "?keyword=" + roundId.substring(0, 8), "核实未确认的活动");
                        if (!found.path("items").isArray() || found.path("total").asLong(-1) != found.path("items").size())
                            throw new Failure("无法确认活动范围，已停止清理");
                        for (var candidate : found.path("items")) {
                            if (marker().equals(candidate.path("description").asString(""))) {
                                if (activityId != 0 || !owned(candidate)) throw new Failure("本轮活动无法唯一确认");
                                activityId = candidate.path("id").asLong(0);
                            }
                        }
                        createPending = false;
                    }
                    if (activityId != 0) {
                        JsonNode current = admin.findForEnd(path());
                        if (current != null) {
                            if (!owned(current)) throw new Failure("活动编号或标记不符，已停止清理");
                            admin.delete(path(), version(current));
                        }
                    }
                }
            }
            phase = "ended"; cleanup = "本轮演示活动已清理"; activityId = 0;
        } catch (RuntimeException e) {
            cleanup = "清理未完成：" + safe(e);
        }
        event("end", cleanup);
        checkpoint();
    }
}
