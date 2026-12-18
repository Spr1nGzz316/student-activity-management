package org.xd.activity;

import jakarta.annotation.PreDestroy;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.xd.activity.ActivityProblem.*;

@Service
final class ActivityDemoService {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String A = "管理员会话甲", B = "管理员会话乙";
    private static final Set<String> BUSY = Set.of("racing", "saving", "applying", "cleaning");
    private static final String SAMPLE_COLLEGE = "演示样例";
    private static final String QUERY = "SELECT owner_username, scenario, round_id, phase, state, operation_epoch FROM activity_demo_round WHERE activity_id = ?";
    private final JdbcTemplate jdbc;
    private final DataSource data;
    private final TransactionTemplate tx;
    private final ActivityService activities;
    private final TransactionTemplate actorTx;
    private final OperationObserver observer;
    private final Semaphore active = new Semaphore(2);
    private final ExecutorService actors = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "activity-demo-actor");
        t.setDaemon(true);
        return t;
    });

    record Values(String location, int capacity, long version) {}
    record EditResult(String name, Integer status, double ms, boolean conflict, long version, String message) {}
    record State(long activityId, String scenario, String roundId, String phase, String title, JsonNode baseline,
                 DemoRound.Roster roster, List<DemoRound.Racer> racers, List<EditResult> results,
                 List<DemoRound.Event> events, Values readback, Values latest, String loser, String error, String cleanup,
                 Boolean passed) {}
    private record Actor(UUID session, String owner, long id, String round, String scenario) {}

    @FunctionalInterface
    interface OperationObserver { void at(String stage, long activityId, long advisoryConnectionId); }
    private record Snapshot(State state, long epoch) {}
    private record Lease(Connection connection, String name, long connectionId) {}
    private record Fence(long id, String owner, String scenario, String roundId, long epoch, Lease lease) {}
    private static final class FenceLost extends RuntimeException {}

    @Autowired
    ActivityDemoService(JdbcTemplate jdbc, DataSource data, TransactionTemplate tx, ActivityService activities) {
        this(jdbc, data, tx, activities, (stage,id,connection) -> {});
    }

    ActivityDemoService(JdbcTemplate jdbc, DataSource data, TransactionTemplate tx, ActivityService activities,
                        OperationObserver observer) {
        this.jdbc = jdbc; this.data = data; this.tx = tx; this.activities = activities; this.observer = observer;
        actorTx = new TransactionTemplate(Objects.requireNonNull(tx.getTransactionManager()));
        actorTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        actorTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @PreDestroy void stop() { actors.shutdown(); }

    private static boolean supports(String scenario) { return "seat".equals(scenario) || "edit".equals(scenario); }
    private static boolean seat(State s) { return "seat".equals(s.scenario()); }
    private static Values values(Activity x) { return new Values(x.location(), x.capacity(), x.version()); }
    private static <T> T decode(JsonNode node, Class<T> type) { return JSON.treeToValue(node, type); }
    private static ActivityProblem unavailable() {
        return new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "演示状态暂不可用，请稍后查看");
    }

    // Use the exact canonical administrator name from the current DB collation.
    private String canonicalOwner(String supplied) {
        var rows = jdbc.query("SELECT username FROM administrator WHERE username = ?",
                (rs, row) -> rs.getString(1), supplied);
        if (rows.size() != 1) throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请重新登录");
        return rows.get(0);
    }

    State create(String supplied, String scenario) {
        final String owner = canonicalOwner(supplied);
        if (!supports(scenario)) throw invalid("请选择报名或编辑演示");
        if (!active.tryAcquire()) throw unavailable();
        try {
            return tx.execute(ignore -> {
                Activity x = activities.createDemo(owner, scenario).activity();
                var m = new Round(new State(x.id(), scenario, UUID.randomUUID().toString(), "ready", x.name(),
                        null, null, List.of(), List.of(), List.of(), null, null, "", "", "", null));
                m.event("prepare", seat(m.source) ? "已创建本行报名演示活动，容量 2 人" : "已创建本行编辑演示活动");
                if (seat(m.source)) {
                    m.roster = roster(owner, m.source);
                    if (!m.roster.matches(1)) throw unavailable();
                    m.baseline = JSON.valueToTree(m.roster);
                    m.racers = pending("等待提交");
                    m.event("seed", "管理接口确认已报名 1/2，剩余 1 个名额");
                } else {
                    var v = values(x);
                    if (!"G324".equals(v.location()) || v.capacity() != 100 || v.version() < 1) throw unavailable();
                    m.baseline = JSON.valueToTree(v);
                    m.event("prepare", "初始地点 G324、容量 100 人、版本 " + v.version());
                }
                State s = m.state();
                if (jdbc.update("INSERT INTO activity_demo_round (activity_id, owner_username, scenario, round_id, phase, state, updated_at) VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP(3))",
                        s.activityId(), owner, s.scenario(), s.roundId(), s.phase(), JSON.writeValueAsString(s)) != 1) throw unavailable();
                return s;
            });
        } finally { active.release(); }
    }

    private State owned(String owner, long id) { return snapshot(owner, id).state(); }

    private Snapshot snapshot(String owner, long id) {
        if (id < 1) throw missing();
        var found = jdbc.query(QUERY, (rs, row) -> {
            if (!owner.equals(rs.getString(1))) throw missing();
            try {
                State s = JSON.readValue(rs.getString(5), State.class);
                if (s.activityId() != id || !supports(s.scenario()) || !s.scenario().equals(rs.getString(2)) ||
                        !s.roundId().equals(rs.getString(3)) || !s.phase().equals(rs.getString(4))) throw unavailable();
                return new Snapshot(s, rs.getLong(6));
            } catch (RuntimeException e) {
                if (e instanceof ActivityProblem a) throw a;
                throw unavailable();
            }
        }, id);
        if (found.size() != 1) throw missing();
        return found.get(0);
    }

    State current(String supplied, long id) {
        final String owner = canonicalOwner(supplied);
        State s = owned(owner, id);
        if (BUSY.contains(s.phase())) {
            State recovered = exclusive(id, false, ignoredLease -> {
                State latest = owned(owner, id);
                if (!BUSY.contains(latest.phase())) return latest;
                var m = new Round(latest);
                // A GET projects interruption only; a CSRF-checked POST may persist it.
                m.phase = "cleaning".equals(m.phase) ? "ended" : "failed";
                reconcile(owner, m);
                if (!"ended".equals(m.phase)) m.passed = false;
                m.error = "上次操作中断，未自动重新提交。请核对活动后结束本轮。";
                m.event("verify", m.error);
                return m.state();
            });
            if (recovered != null) s = recovered;
        }
        if ("cleaned".equals(s.phase())) throw missing();
        // While cleanup is active a committed row and its marker change together; never use stale rows for writes.
        activities.demoDetail(owner, id, s.scenario());
        return s;
    }

    State action(String supplied, long id, String expected, String action) {
        final String owner = canonicalOwner(supplied);
        State before = owned(owner, id);
        if (!before.roundId().equals(expected)) throw conflict("演示轮次已变化，请重新打开");
        try {
            return exclusive(id, true, lease -> {
            Snapshot candidate = snapshot(owner, id);
            if (!candidate.state().roundId().equals(expected)) throw conflict("演示轮次已变化，请重新打开");
            if ("cleaned".equals(candidate.state().phase())) throw missing();
            Fence fence = claim(lease, owner, candidate);
            // A prior transaction can commit while claim waits for its round-row lock.
            // Only dispatch against the committed snapshot observed after the claim.
            Snapshot current = snapshot(owner, id);
            State s = current.state();
            if (current.epoch() != fence.epoch() || !s.roundId().equals(expected)
                    || !s.scenario().equals(fence.scenario())) throw new FenceLost();
            if ("cleaned".equals(s.phase())) throw missing();
            activities.demoDetail(owner, id, s.scenario());
            var m = new Round(s);
            m.fence = fence;
            if (BUSY.contains(s.phase())) {
                m.phase = "cleaning".equals(s.phase()) ? "ended" : "failed";
                m.error = "上次操作中断，未自动重新提交。请核对活动后结束本轮。";
                reconcile(owner, m);
                m.event("verify", m.error);
                if ("failed".equals(m.phase)) {
                    m.passed = false;
                    if ("end".equals(action)) {
                        m.phase = "ended";
                        m.event("end", "演示已结束，活动和本轮记录仍保留");
                    }
                }
                return save(m);
            }
            switch (action) {
                case "race", "first-a", "first-b" -> {
                    require("ready".equals(s.phase()) && (!seat(s) || "race".equals(action)));
                    m.phase = seat(s) ? "racing" : "saving";
                    save(m);
                    try { if (seat(s)) raceSeat(owner, m); else raceEdit(owner, m, action); }
                    catch (FenceLost e) { throw e; }
                    catch (RuntimeException e) { m.fail("未能确认本轮提交结果，未自动重发"); }
                    return save(m);
                }
                case "roster" -> {
                    require(seat(s));
                    m.roster = roster(owner, s);
                    return save(m);
                }
                case "load" -> {
                    require(!seat(s) && ("conflict".equals(s.phase()) || "review".equals(s.phase())));
                    m.latest = values(activities.demoDetail(owner, id, s.scenario()).activity());
                    if (!Objects.equals(m.latest, m.readback)) m.fail("活动已有其他变化，本轮不会自动重试");
                    else {
                        m.phase = "review";
                        m.event("load", "已读取最新版本 " + m.latest.version() + "，待人工确认旧草稿");
                    }
                    return save(m);
                }
                case "apply" -> {
                    require(!seat(s) && "review".equals(s.phase()));
                    m.phase = "applying";
                    save(m);
                    try { apply(owner, m); }
                    catch (FenceLost e) { throw e; }
                    catch (RuntimeException e) { m.fail("未能确认重新应用结果，未自动重发"); }
                    return save(m);
                }
                case "end" -> {
                    require(!"ended".equals(s.phase()));
                    m.phase = "ended"; m.error = "";
                    m.event("end", "演示已结束，活动和本轮记录仍保留");
                    return save(m);
                }
                case "cleanup" -> {
                    require("ended".equals(s.phase()));
                    m.phase = "cleaning";
                    save(m);
                    try {
                        return actorTx.execute(ignore -> {
                            guard(fence, true);
                            Activity record = activities.demoDetail(owner, id, s.scenario()).activity();
                            activities.deleteDemo(owner, id, s.scenario(), record.version());
                            m.phase = "cleaned"; m.error = ""; m.cleanup = "本轮演示活动已清理";
                            m.event("cleanup", m.cleanup);
                            return save(m);
                        });
                    } catch (FenceLost e) { throw e; }
                    catch (RuntimeException e) {
                        // Commit may have succeeded despite a dropped connection. Never overwrite confirmed cleanup.
                        State after = owned(owner, id);
                        if ("cleaned".equals(after.phase())) return after;
                        if (!"cleaning".equals(after.phase())) throw unavailable();
                        activities.demoDetail(owner, id, s.scenario());
                        var recovery = new Round(after);
                        recovery.fence = fence;
                        recovery.phase = "ended";
                        recovery.error = "清理未确认，活动仍在，可重新核对后重试";
                        recovery.event("cleanup", recovery.error);
                        return save(recovery);
                    }
                }
                default -> throw invalid("无效演示操作");
            }
            });
        } catch (FenceLost e) {
            throw conflict("本轮操作已被接管，请同步最新状态");
        }
    }

    private static void require(boolean valid) { if (!valid) throw conflict("当前轮次不能执行该操作"); }

    private Fence claim(Lease lease, String owner, Snapshot current) {
        State s = current.state();
        // Atomically increment on the same physical connection retaining GET_LOCK. CAS
        // forbids a stale snapshot, and the server-side identity condition forbids reconnect/lock loss.
        long next;
        try { next = Math.incrementExact(current.epoch()); }
        catch (ArithmeticException e) { throw unavailable(); }
        try (var q = lease.connection().prepareStatement("""
                UPDATE activity_demo_round SET operation_epoch=?, updated_at=CURRENT_TIMESTAMP(3)
                WHERE activity_id=? AND owner_username=? AND scenario=? AND round_id=? AND operation_epoch=?
                  AND phase <> 'cleaned' AND IS_USED_LOCK(?)=CONNECTION_ID() AND CONNECTION_ID()=?
                """)) {
            q.setLong(1,next); q.setLong(2,s.activityId()); q.setString(3,owner);
            q.setString(4,s.scenario()); q.setString(5,s.roundId()); q.setLong(6,current.epoch());
            q.setString(7,lease.name()); q.setLong(8,lease.connectionId());
            if (q.executeUpdate() != 1) throw new FenceLost();
        } catch (SQLException e) { throw new FenceLost(); }
        return new Fence(s.activityId(),owner,s.scenario(),s.roundId(),next,lease);
    }

    private State save(Round m) {
        State s = m.state();
        Fence f = Objects.requireNonNull(m.fence);
        if (jdbc.update("""
                UPDATE activity_demo_round SET phase=?, state=?, updated_at=CURRENT_TIMESTAMP(3)
                WHERE activity_id=? AND owner_username=? AND scenario=? AND round_id=? AND operation_epoch=?
                  AND IS_USED_LOCK(?)=?
                """,s.phase(),JSON.writeValueAsString(s),f.id(),f.owner(),f.scenario(),f.roundId(),f.epoch(),
                f.lease().name(),f.lease().connectionId()) != 1) throw new FenceLost();
        return s;
    }

    private void guard(Fence f, boolean exclusive) {
        // Workers share a round-row lock through business commit, permitting real concurrent activity writes.
        // Takeover (an exclusive UPDATE) cannot slip between this check and either worker's commit.
        var epoch = jdbc.query("""
                SELECT operation_epoch FROM activity_demo_round
                WHERE activity_id=? AND owner_username=? AND scenario=? AND round_id=?
                """ + (exclusive ? " FOR UPDATE" : " FOR SHARE"),
                (rs,row) -> rs.getLong(1), f.id(),f.owner(),f.scenario(),f.roundId());
        Long holder = jdbc.queryForObject("SELECT IS_USED_LOCK(?)", Long.class, f.lease().name());
        if (epoch.size()!=1 || epoch.get(0)!=f.epoch() || !Objects.equals(holder,f.lease().connectionId()))
            throw new FenceLost();
    }

    private void reconcile(String owner, Round m) {
        State s = m.source;
        if (seat(s)) m.roster = roster(owner,s);
        else m.readback = values(activities.demoDetail(owner,s.activityId(),s.scenario()).activity());
    }

    private void observe(String step, Round m) {
        observer.at(step,m.source.activityId(),m.fence.lease().connectionId());
    }

    private static boolean databaseLock(Connection connection, String query, String lock) throws SQLException {
        try (var q = connection.prepareStatement(query)) {
            q.setQueryTimeout(3);
            q.setString(1, lock);
            try (var r = q.executeQuery()) { return r.next() && r.getInt(1) == 1 && !r.wasNull(); }
        }
    }

    private <T> T exclusive(long id, boolean mustLock, Function<Lease,T> work) {
        if (!active.tryAcquire()) {
            if (mustLock) throw conflict("有其他演示操作在进行，请先同步");
            return null;
        }
        String name = "activity.demo.v1." + id;
        try (var c = data.getConnection()) {
            boolean acquired;
            try { acquired = databaseLock(c, "SELECT GET_LOCK(?, 0)", name); }
            catch (SQLException e) {
                discard(c);
                throw e;
            }
            if (!acquired) {
                if (mustLock) throw conflict("另一窗口正在操作本轮，请稍后同步");
                return null;
            }
            try {
                long connectionId;
                try (var q = c.prepareStatement("SELECT CONNECTION_ID()"); var r = q.executeQuery()) {
                    if (!r.next() || !c.getAutoCommit()) throw new SQLException("Invalid advisory session");
                    connectionId = r.getLong(1);
                }
                return work.apply(new Lease(c, name, connectionId));
            } finally {
                try {
                    if (!databaseLock(c, "SELECT RELEASE_LOCK(?)", name)) discard(c);
                } catch (SQLException | RuntimeException e) { discard(c); }
            }
        } catch (SQLException e) {
            if (mustLock) throw unavailable();
            return null;
        } finally { active.release(); }
    }

    private static void discard(Connection connection) {
        try { connection.abort(Runnable::run); } catch (SQLException | RuntimeException ignored) {}
    }

    private <T> T as(Actor actor, State s, Supplier<T> work) {
        if (actor.id() != s.activityId() || !actor.round().equals(s.roundId()) || !actor.scenario().equals(s.scenario()))
            throw unavailable();
        var prior = SecurityContextHolder.getContext();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null,
                List.of(new SimpleGrantedAuthority("ROLE_DEMO_ACTOR"))));
        SecurityContextHolder.setContext(context);
        try {
            var authenticated = SecurityContextHolder.getContext().getAuthentication();
            if (authenticated == null || !authenticated.isAuthenticated() || authenticated.getPrincipal() != actor)
                throw unavailable();
            return work.get();
        } finally {
            SecurityContextHolder.clearContext();
            if (prior.getAuthentication() != null) SecurityContextHolder.setContext(prior);
        }
    }

    private static Actor actor(String owner, State s) {
        return new Actor(UUID.randomUUID(), owner, s.activityId(), s.roundId(), s.scenario());
    }

    private <T> List<T> simultaneous(Supplier<T> first, Supplier<T> second) {
        var release = new CountDownLatch(1);
        CompletableFuture<T> left = CompletableFuture.supplyAsync(() -> waitFor(release, first), actors);
        CompletableFuture<T> right = CompletableFuture.supplyAsync(() -> waitFor(release, second), actors);
        release.countDown();
        try {
            CompletableFuture.allOf(left, right).join();
            return List.of(left.join(), right.join());
        } catch (CompletionException e) {
            if (e.getCause() instanceof FenceLost lost) throw lost;
            throw e;
        }
    }

    private static <T> T waitFor(CountDownLatch release, Supplier<T> work) {
        try { release.await(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw unavailable(); }
        return work.get();
    }

    private static double ms(long since) { return Math.round((System.nanoTime() - since) / 1000.0) / 1000.0; }

    private static List<DemoRound.Racer> pending(String status) {
        return List.of(new DemoRound.Racer(DemoRound.A, status, null, null, false, false, ""),
                new DemoRound.Racer(DemoRound.B, status, null, null, false, false, ""));
    }

    private DemoRound.Roster roster(String owner, State s) {
        Activity x = activities.demoDetail(owner, s.activityId(), s.scenario()).activity();
        var list = activities.demoRoster(owner, s.activityId(), s.scenario());
        List<String> names = list.items().stream().map(p -> {
            String expected = switch (p.name()) {
                case DemoRound.SEED -> "139****0001";
                case DemoRound.A -> "139****0002";
                case DemoRound.B -> "139****0003";
                default -> "";
            };
            return expected.equals(p.maskedPhone()) && SAMPLE_COLLEGE.equals(p.college()) ? p.name() : "非本轮人员（已隐藏）";
        }).toList();
        return new DemoRound.Roster(x.registeredCount(), x.capacity(), list.registeredCount(), list.capacity(), list.total(), names);
    }

    private DemoRound.Racer sign(Actor scope, Round m, String who, String number) {
        return as(scope, m.source, () -> {
            long start = System.nanoTime();
            try {
                actorTx.executeWithoutResult(ignore -> {
                    guard(m.fence, false);
                    activities.registerDemo(scope.owner(), scope.id(), new Activity.Registration(who, number, SAMPLE_COLLEGE));
                });
                return new DemoRound.Racer(who, "报名成功", 201, ms(start), true, false, "业务服务确认报名成功");
            } catch (ActivityProblem reason) {
                boolean full = reason.status == HttpStatus.CONFLICT && "报名人数已满".equals(reason.getMessage());
                return new DemoRound.Racer(who, full ? "名额已满" : "结果异常", reason.status.value(), ms(start),
                        false, full, full ? "报名人数已满" : "报名未取得预期结果");
            } catch (FenceLost e) { throw e; }
            catch (RuntimeException e) {
                return new DemoRound.Racer(who, "请求失败", null, ms(start), false, false, "未确认报名结果");
            }
        });
    }

    private void raceSeat(String owner, Round m) {
        State s = m.source;
        if (!roster(owner, s).matches(1)) { m.fail("本行不再符合容量 2、已报名 1 的演示条件，未提交"); return; }
        Actor a = actor(owner, s), b = actor(owner, s);
        m.racers = pending("正在提交");
        m.event("race", "同时触发甲、乙两份真实报名操作");
        save(m);
        observe("before-business",m);
        m.racers = simultaneous(() -> sign(a,m,DemoRound.A,"13900000002"), () -> sign(b,m,DemoRound.B,"13900000003"));
        observe("after-business",m);
        for (var r : m.racers) m.event("response", r.name() + "：" + r.status() + (r.code() == null ? "" : " · 业务状态 " + r.code()) + " · " + r.ms() + " ms");
        m.roster = roster(owner,s);
        m.passed = DemoRound.valid(decode(m.baseline, DemoRound.Roster.class), m.roster, m.racers);
        if (!m.passed) { m.fail("实际报名结果与管理名单未同时满足验收条件"); return; }
        m.phase = "passed";
        m.event("verify", "独立回读 2/2，保留原报名者且仅一名竞争者入选");
    }

    private static Activity.Form form(Activity original, String actor) {
        return new Activity.Form(original.name(), original.typeId(), original.description(), original.startTime(),
                original.endTime(), A.equals(actor) ? "G328" : original.location(), original.registrationDeadline(),
                B.equals(actor) ? 200 : original.capacity(), original.liveUrl(), original.pageExpiresAt(), List.of(), original.version());
    }

    private EditResult write(Actor scope, Round m, String who, Activity source) {
        return as(scope, m.source, () -> {
            long start = System.nanoTime();
            try {
                Activity changed = actorTx.execute(ignore -> {
                    guard(m.fence, false);
                    return activities.editDemo(scope.owner(), scope.id(), form(source, who)).activity();
                });
                return new EditResult(who, 200, ms(start), false, changed.version(), "保存成功");
            } catch (ActivityProblem e) {
                boolean conflict = e.status == HttpStatus.CONFLICT && "ACTIVITY_VERSION_CONFLICT".equals(e.code);
                return new EditResult(who, e.status.value(), ms(start), conflict, 0,
                        conflict ? "活动已被另一会话修改（版本冲突）" : "保存未取得预期结果");
            } catch (FenceLost e) { throw e; }
            catch (RuntimeException e) { return new EditResult(who, null, ms(start), false, 0, "未确认保存结果"); }
        });
    }

    private void raceEdit(String owner, Round m, String order) {
        var s = m.source;
        Actor a = actor(owner, s), b = actor(owner, s);
        if (a.session().equals(b.session())) throw unavailable();
        var opened = simultaneous(
                () -> as(a, s, () -> activities.demoDetail(a.owner(), a.id(), a.scenario()).activity()),
                () -> as(b, s, () -> activities.demoDetail(b.owner(), b.id(), b.scenario()).activity()));
        Activity left = opened.get(0), right = opened.get(1);
        Values same = decode(m.baseline, Values.class);
        if (!left.equals(right) || !values(left).equals(same)) {
            m.fail("两份编辑已不再基于相同初始版本，未提交"); return;
        }
        m.event("prepare", "同一授权管理员的两个独立演示会话已分别读到版本 " + same.version());
        m.event("race", switch (order) {
            case "first-a" -> "甲先提交，乙收到甲的结果后仍用原版本提交";
            case "first-b" -> "乙先提交，甲收到乙的结果后仍用原版本提交";
            default -> "同时触发基于相同版本的两份编辑，不预定胜者";
        });
        save(m);
        observe("before-business",m);
        Supplier<EditResult> one = () -> write(a, m, A, left), two = () -> write(b, m, B, right);
        m.results = switch (order) {
            case "first-a" -> List.of(one.get(), two.get());
            case "first-b" -> List.of(two.get(), one.get());
            default -> simultaneous(one, two);
        };
        observe("after-business",m);
        for (var e : m.results) m.event("response", e.name() + "：" + e.message() + (e.status() == null ? "" : " · 业务状态 " + e.status()) + " · " + e.ms() + " ms");
        Activity persisted = activities.demoDetail(owner, s.activityId(), s.scenario()).activity();
        m.readback = values(persisted);
        var winner = m.results.stream().filter(e -> Integer.valueOf(200).equals(e.status())).findFirst().orElse(null);
        var loser = m.results.stream().filter(e -> Integer.valueOf(409).equals(e.status()) && e.conflict()).findFirst().orElse(null);
        long next = same.version() + 1;
        if (winner == null || loser == null || winner.version() != next ||
                !(A.equals(winner.name()) ? new Values("G328",100,next) : new Values("G324",200,next)).equals(m.readback) ||
                !sameOtherFields(left, persisted)) {
            m.fail("未能同时确认一次版本冲突及成功方的实际写入"); return;
        }
        m.loser = loser.name(); m.phase = "conflict"; m.passed = true;
        m.event("verify", "独立管理回读核对成功方的字段和版本，冲突方草稿仍保留");
    }

    private static boolean sameOtherFields(Activity original, Activity saved) {
        // Audit exact persistence of all other business fields (not just the two cards on the screen).
        return original.id() == saved.id() && original.typeId() == saved.typeId() &&
                Objects.equals(original.name(), saved.name()) && Objects.equals(original.description(), saved.description()) &&
                Objects.equals(original.startTime(), saved.startTime()) && Objects.equals(original.endTime(), saved.endTime()) &&
                Objects.equals(original.registrationDeadline(), saved.registrationDeadline()) &&
                Objects.equals(original.liveUrl(), saved.liveUrl()) && Objects.equals(original.publicCode(), saved.publicCode()) &&
                Objects.equals(original.publishedAt(), saved.publishedAt()) && Objects.equals(original.pageExpiresAt(), saved.pageExpiresAt()) &&
                original.registeredCount() == saved.registeredCount() && original.status() == saved.status() &&
                Objects.equals(original.demoScenario(), saved.demoScenario());
    }

    private void apply(String owner, Round m) {
        State s = m.source;
        Activity current = activities.demoDetail(owner, s.activityId(), s.scenario()).activity();
        if (!values(current).equals(m.latest)) { m.fail("活动已继续变化，未重新提交"); return; }
        observe("before-business",m);
        EditResult result = write(actor(owner, s), m, m.loser, current);
        observe("after-business",m);
        m.event("apply", "手动应用：" + result.message());
        Activity saved = activities.demoDetail(owner, s.activityId(), s.scenario()).activity();
        m.readback = values(saved);
        if (!Integer.valueOf(200).equals(result.status()) || result.version() != m.latest.version() + 1 ||
                !new Values("G328",200,m.latest.version() + 1).equals(m.readback) || !sameOtherFields(current,saved)) {
            m.fail("未能独立确认两处修改和最新版本"); return;
        }
        m.phase = "passed"; m.passed = true;
        m.event("verify", "独立管理回读确认 G328、200 人，两项修改均保留");
    }

    private static final class Round {
        final State source;
        Fence fence;
        String phase, loser, error, cleanup;
        JsonNode baseline;
        DemoRound.Roster roster;
        Values readback, latest;
        List<DemoRound.Racer> racers;
        List<EditResult> results;
        final List<DemoRound.Event> events;
        Boolean passed;

        Round(State s) {
            source = s; phase = s.phase(); loser = s.loser(); error = s.error(); cleanup = s.cleanup();
            baseline = s.baseline(); roster = s.roster(); readback = s.readback(); latest = s.latest();
            racers = s.racers(); results = s.results(); events = new ArrayList<>(s.events()); passed = s.passed();
        }
        State state() {
            return new State(source.activityId(), source.scenario(), source.roundId(), phase, source.title(),
                    baseline, roster, racers, results, List.copyOf(events), readback, latest, loser, error, cleanup, passed);
        }
        void event(String step, String message) {
            if (events.size() >= 32) events.remove(0);
            events.add(new DemoRound.Event(Instant.now().toString(), step, message));
        }
        void fail(String message) {
            phase = "failed"; passed = false; error = message; event("verify", error);
        }
    }
}

