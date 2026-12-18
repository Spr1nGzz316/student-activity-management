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

final class DemoEditRound {
    static final String A = "管理员会话甲", B = "管理员会话乙";
    private static final String API = "/api/activities";
    private static final Set<String> BUSY = Set.of("preparing", "saving", "applying");
    record Values(String location, int capacity, long version) {}
    record State(String roundId, String title, String phase, Values baseline, Values readback, Values latest,
                 List<EditResult> results, List<String> events, String loser, String error, String cleanup, Boolean passed) {}
    private record Saved(long id, boolean createPending, State state) {}

    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayDeque<Long> writes = new ArrayDeque<>();
    private final DemoApi api;
    private final Path file;
    private long id;
    private boolean createPending;
    private String roundId = "", phase = "idle", loser = "", error = "", cleanup = "";
    private Values baseline, readback, latest;
    private List<EditResult> results = List.of();
    private final List<String> events = new ArrayList<>();
    private Boolean passed;
    private volatile State visible;

    DemoEditRound(DemoApi api, Path file) {
        this.api = api;
        this.file = file;
        restore();
        visible = snapshot();
    }

    State state() { return visible; }
    private String title() { return roundId.isBlank() ? "" : "书院交流会 · 双会话编辑 " + roundId.substring(0, 8); }
    private String marker() { return "仅用于双会话编辑演示：" + roundId; }
    private String path() { return API + "/" + id; }
    private State snapshot() {
        return new State(roundId, title(), phase, baseline, readback, latest, results, List.copyOf(events),
                loser, error, cleanup, passed);
    }

    private static ActivityProblem unavailable() {
        return new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "编辑演示快照不可用");
    }

    private void restore() {
        if (file == null || Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65_536) throw unavailable();
            Saved saved = JSON.readValue(Files.readAllBytes(file), Saved.class);
            State s = saved.state();
            roundId = UUID.fromString(s.roundId()).toString();
            if (!title().equals(s.title()) || saved.id() < 0) throw unavailable();
            id = saved.id(); createPending = saved.createPending();
            phase = s.phase(); baseline = s.baseline(); latest = s.latest(); readback = s.readback();
            results = List.copyOf(s.results()); events.addAll(s.events());
            loser = s.loser(); error = s.error(); cleanup = s.cleanup(); passed = s.passed();
            if (BUSY.contains(phase)) fail("上次演示中断，不会自动重发。请结束本轮后重新开始。");
        } catch (IOException | RuntimeException e) { throw unavailable(); }
    }

    private void checkpoint() {
        State state = snapshot();
        if (file != null) {
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            try {
                Files.write(temp, JSON.writeValueAsBytes(new Saved(id, createPending, state)),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) { throw unavailable(); }
        }
        visible = state;
    }

    private void event(String msg) { if (events.size() < 24) events.add(Instant.now().toString() + " · " + msg); }
    private void fail(String msg) { phase = "failed"; passed = false; error = msg; event(msg); }

    State run(String action, String expected) {
        if (!lock.tryLock()) throw conflict("另一窗口正在操作，请先同步进度");
        try {
            if (!roundId.equals(expected)) throw conflict("轮次已更新，请先同步进度");
            boolean allowed = switch (action) {
                case "prepare" -> "idle".equals(phase) || "ended".equals(phase);
                case "race", "first-a", "first-b" -> "ready".equals(phase);
                case "load" -> "conflict".equals(phase) || "review".equals(phase);
                case "apply" -> "review".equals(phase);
                case "end" -> !Set.of("idle", "ended").contains(phase);
                default -> false;
            };
            if (!allowed) throw conflict("请按界面显示的顺序操作");
            long now = System.nanoTime();
            while (!writes.isEmpty() && now - writes.peekFirst() >= 60_000_000_000L) writes.removeFirst();
            if (writes.size() >= 24) throw new ActivityProblem(HttpStatus.TOO_MANY_REQUESTS, "操作较频繁，请稍后再试");
            writes.addLast(now);
            try {
                switch (action) {
                    case "prepare" -> prepare();
                    case "load" -> load();
                    case "apply" -> apply();
                    case "end" -> end();
                    default -> race(action);
                }
            } catch (ActivityProblem e) {
                throw e;
            } catch (RuntimeException e) {
                String message = e instanceof Failure ? e.getMessage() : "未收到可核验的演示结果";
                if ("end".equals(action)) { cleanup = "清理未完成：" + message; event(cleanup); }
                else fail(message);
            }
            checkpoint();
            return visible;
        } finally { lock.unlock(); }
    }

    private void prepare() {
        roundId = UUID.randomUUID().toString(); id = 0; createPending = false;
        phase = "preparing"; baseline = readback = latest = null;
        results = List.of(); passed = null; error = cleanup = loser = ""; events.clear();
        checkpoint();
        try (var a = api.admin()) {
            long type = a.get(API + "/types", "读取活动类型").path(0).path("id").asLong(0);
            if (type <= 0) throw new Failure("演示实例尚无活动类型");
            String day = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(7).toString();
            Map<String, Object> form = Map.of("name", title(), "description", marker(), "typeId", type,
                    "location", "G324", "capacity", 100, "startTime", day + "T15:00:00",
                    "endTime", day + "T17:00:00", "registrationDeadline", day + "T12:00:00");
            createPending = true;
            checkpoint();
            JsonNode created = a.create(API, form, "创建本轮隔离活动", 201);
            if (!owned(created)) throw new Failure("创建活动的轮次标记不符");
            id = created.path("id").asLong(0); createPending = false;
            checkpoint();
            try (var b = api.admin()) {
                distinct(a, b);
                baseline = values(detail(a));
                if (!new Values("G324", 100, DemoRound.version(created)).equals(baseline)
                        || !values(detail(b)).equals(baseline)) throw new Failure("两个独立会话读取的原值或版本不一致");
            }
            phase = "ready";
            event("甲、乙分别认证并回读：地点 G324、容量 100、版本 " + baseline.version());
        }
    }

    private static void distinct(DemoApi.Session a, DemoApi.Session b) {
        if (a.sessionId().equals(b.sessionId())) throw new Failure("未取得相互独立的管理员认证会话");
    }

    private boolean owned(JsonNode node) {
        long n = node.path("id").asLong(0);
        return n > 0 && (id == 0 || id == n) && title().equals(node.path("name").asString(""))
                && marker().equals(node.path("description").asString(""));
    }

    private JsonNode detail(DemoApi.Session caller) {
        if (id <= 0) throw new Failure("尚未取得本轮活动");
        JsonNode node = caller.get(path(), "回读本轮活动").path("activity");
        if (!owned(node)) throw new Failure("活动标记不符，已停止操作");
        return node;
    }

    private static Values values(JsonNode node) {
        return new Values(node.path("location").asString(""), node.path("capacity").asInt(-1), DemoRound.version(node));
    }

    private static boolean sameUnedited(JsonNode before, JsonNode after) {
        for (String field : List.of("id", "name", "typeId", "description", "startTime", "endTime",
                "registrationDeadline", "liveUrl", "pageExpiresAt", "publicCode", "publishedAt", "registeredCount", "status")) {
            if (!before.path(field).equals(after.path(field))) return false;
        }
        return true;
    }

    private Map<String, Object> edit(JsonNode activity, Values from, String who) {
        var data = new HashMap<String, Object>();
        for (String field : List.of("name", "typeId", "description", "startTime", "endTime", "registrationDeadline", "liveUrl", "pageExpiresAt")) {
            JsonNode node = activity.path(field);
            if (!node.isMissingNode() && !node.isNull()) data.put(field, field.equals("typeId") ? node.asLong() : node.asString());
        }
        data.put("location", A.equals(who) ? "G328" : from.location());
        data.put("capacity", B.equals(who) ? 200 : from.capacity());
        data.put("version", from.version());
        return data;
    }


    private void race(String mode) {
        phase = "saving"; checkpoint();
        JsonNode original;
        try (var a = api.admin(); var b = api.admin()) {
            distinct(a, b);
            JsonNode left = detail(a), right = detail(b);
            if (!values(left).equals(baseline) || !values(right).equals(baseline))
                throw new Failure("提交前活动已变更，本轮未提交");
            if (!sameUnedited(left, right)) throw new Failure("两个独立会话读取的活动字段不一致");
            original = left;
            var ra = a.edit(path(), edit(left, baseline, A));
            var rb = b.edit(path(), edit(right, baseline, B));
            if ("race".equals(mode)) {
                event("同一触发同时提交甲、乙的原版本草稿；不预定胜者");
                visible = snapshot();
                var p = submitEdit(ra, A);
                var q = submitEdit(rb, B);
                results = List.of(p.join(), q.join());
            } else {
                boolean aFirst = "first-a".equals(mode);
                String first = aFirst ? A : B, second = aFirst ? B : A;
                event(first + "先提交；收到结果后，" + second + "仍用原版本提交");
                visible = snapshot();
                results = List.of(submitEdit(aFirst ? ra : rb, first).join(), submitEdit(aFirst ? rb : ra, second).join());
            }
            for (EditResult r : results) event(r.name() + "：" + r.message() + "，"
                    + (r.status() == null ? "未取得状态码" : "HTTP " + r.status()) + " · " + r.ms() + " ms");
        }
        try (var read = api.admin()) {
            JsonNode current = detail(read);
            readback = values(current);
            if (!sameUnedited(original, current)) throw new Failure("独立管理接口回读发现非演示字段变化");
        }
        var winners = results.stream().filter(r -> Integer.valueOf(200).equals(r.status())).toList();
        var rejects = results.stream().filter(r -> Integer.valueOf(409).equals(r.status()) && r.conflict()).toList();
        long next = baseline.version() + 1;
        if (winners.size() != 1 || rejects.size() != 1 || winners.get(0).version() != next) {
            fail("没有取得一次成功和一次明确的活动版本冲突");
            return;
        }
        Values expected = A.equals(winners.get(0).name()) ? new Values("G328", 100, next) : new Values("G324", 200, next);
        if (!expected.equals(readback)) {
            fail("独立管理接口回读的字段或版本与成功方不符");
            return;
        }
        loser = rejects.get(0).name(); phase = "conflict"; passed = true;
        event("独立管理接口仅回读到成功方的修改；旧草稿已保留，尚未重试");
    }

    private void load() {
        try (var read = api.admin()) {
            latest = values(detail(read));
            if (!latest.equals(readback)) throw new Failure("隔离活动已变化，请结束本轮后重跑");
        }
        phase = "review";
        event("已读取最新值和版本 " + latest.version() + "；请核对后明确应用冲突方草稿");
    }

    private void apply() {
        phase = "applying"; checkpoint();
        JsonNode current;
        try (var retry = api.admin()) {
            current = detail(retry);
            if (!values(current).equals(latest)) throw new Failure("活动已变化，未提交保留的草稿");
            EditResult result = submitEdit(retry.edit(path(), edit(current, latest, loser)), loser).join();
            event("手动重试：" + result.message() + (result.status() == null ? "" : " · HTTP " + result.status()));
            if (!Integer.valueOf(200).equals(result.status()) || result.version() != latest.version() + 1)
                throw new Failure("手动重试未取得预期保存响应");
        }
        try (var verify = api.admin()) {
            JsonNode finalValue = detail(verify);
            readback = values(finalValue);
            if (!sameUnedited(current, finalValue)) throw new Failure("重新应用后有非演示字段变化");
        }
        if (!new Values("G328", 200, latest.version() + 1).equals(readback))
            throw new Failure("独立管理接口未确认两个修改及最终版本");
        phase = "passed"; passed = true;
        event("独立管理接口确认地点 G328、容量 200，两项修改保留");
    }

    private void end() {
        if (id > 0 || createPending) {
            try (var a = api.admin()) {
                if (createPending) {
                    var matches = a.get(API + "?keyword=" + roundId.substring(0,8), "核实未确认的演示活动");
                    if (!matches.path("items").isArray() || matches.path("total").asLong(-1) != matches.path("items").size())
                        throw new Failure("无法确认唯一演示活动，已停止清理");
                    for (JsonNode candidate : matches.path("items")) if (marker().equals(candidate.path("description").asString(""))) {
                        if (id != 0 || !owned(candidate)) throw new Failure("无法确认唯一演示活动，已停止清理");
                        id = candidate.path("id").asLong(0);
                    }
                    createPending = false;
                }
                if (id > 0) {
                    JsonNode node = a.findForEnd(path());
                    if (node != null) {
                        if (!owned(node)) throw new Failure("活动编号或标记不符，已停止清理");
                        a.delete(path(), DemoRound.version(node));
                    }
                }
            }
        }
        phase = "ended"; id = 0; cleanup = "本轮独立活动已清理"; event(cleanup);
    }
}

