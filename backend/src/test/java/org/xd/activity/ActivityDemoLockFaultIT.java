package org.xd.activity;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Destructive only to the named lock-owning connection of a fixture round on a dedicated, fresh
 * loopback MySQL. Two separate service instances, real JDBC/out-of-transaction readbacks, no HTTP hooks.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "ACTIVITY_FAULT_TEST", matches = "fresh-loopback-33375")
class ActivityDemoLockFaultIT {
    private static final String OWNER = "admin";
    @Autowired ActivityDemoService nextWindow;
    @Autowired ActivityService activities;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource data;
    @Autowired TransactionTemplate tx;
    @Autowired Environment environment;
    private final Set<Long> fixtureIds = new HashSet<>();

    private record Stored(long epoch, String phase, String json, String updated) {}
    private record Facts(long version, String location, int capacity, long participants, Set<String> names) {}

    @BeforeEach void ensureOnlyTheTestDatabase() {
        String url = environment.getProperty("spring.datasource.url", "");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:33375/activity_fault_it(?:\\?.*)?"),
                "Refusing to run lock fault injection on a non-fixture datasource");
        assertEquals("activity_fault_it", jdbc.queryForObject("SELECT DATABASE()", String.class));
        assertEquals(33375, jdbc.queryForObject("SELECT @@port", Integer.class));
    }

    @AfterEach void cleanFixtures() {
        for (long id : fixtureIds) {
            try {
                var s = nextWindow.current(OWNER,id);
                if (!"ended".equals(s.phase())) s = action(s,"end");
                assertEquals("cleaned", action(s,"cleanup").phase());
            } catch (ActivityProblem e) {
                if (e.status.value() != 404) throw e;
            }
        }
    }

    private ActivityDemoService.State create(String scenario) {
        var r = nextWindow.create(OWNER,scenario);
        fixtureIds.add(r.activityId());
        return r;
    }

    private ActivityDemoService.State action(ActivityDemoService.State s, String verb) {
        return nextWindow.action(OWNER,s.activityId(),s.roundId(),verb);
    }

    private Stored stored(long id) {
        return jdbc.queryForObject("""
                SELECT operation_epoch, phase, CAST(state AS CHAR CHARACTER SET utf8mb4), updated_at
                FROM activity_demo_round WHERE activity_id=?
                """, (rs,row) -> new Stored(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4)), id);
    }

    private Facts facts(ActivityDemoService.State s) {
        Activity a = activities.demoDetail(OWNER,s.activityId(),s.scenario()).activity();
        var names = new HashSet<String>();
        if ("seat".equals(s.scenario())) {
            var roster = activities.demoRoster(OWNER,s.activityId(),"seat");
            assertEquals(a.registeredCount(),roster.total());
            assertEquals(a.registeredCount(),roster.items().size());
            for (var p : roster.items()) assertTrue(names.add(p.name()),"duplicate participant");
        }
        return new Facts(a.version(),a.location(),a.capacity(),a.registeredCount(),Set.copyOf(names));
    }

    private Long holds(long id) {
        return jdbc.queryForObject("SELECT IS_USED_LOCK(?)", Long.class, "activity.demo.v1." + id);
    }

    private void cut(long id, long exactOwner) {
        assertTrue(fixtureIds.contains(id));
        assertTrue(exactOwner > 0);
        assertEquals(exactOwner,holds(id),"observer and MySQL disagree on the targeted lock owner");
        jdbc.execute("KILL CONNECTION " + exactOwner);
        // KILL acknowledges the request before the target connection has necessarily released its locks.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        Long held;
        while ((held = holds(id)) != null && System.nanoTime() < deadline) {
            assertEquals(exactOwner,held,"unexpected named-lock owner before takeover");
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        assertNull(held,"fixture advisory lock still held after MySQL acknowledged disconnect");
    }

    private static void conflict(Runnable write) {
        assertEquals(409,assertThrows(ActivityProblem.class,write::run).status.value());
    }

    private static final class Pause implements ActivityDemoService.OperationObserver {
        private final String stage;
        private final long id;
        private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        private final AtomicLong holder = new AtomicLong();
        private final AtomicBoolean once = new AtomicBoolean();

        Pause(String stage,long id) { this.stage = stage; this.id = id; }

        @Override public void at(String current,long activityId,long connectionId) {
            if (this.id == activityId && stage.equals(current) && once.compareAndSet(false,true)) {
                holder.set(connectionId);
                entered.countDown();
                await(release);
            }
        }

        private static void await(CountDownLatch signal) {
            try {
                if (!signal.await(15,TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting for test barrier");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Fixture interrupted",e);
            }
        }
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({"seat,before-business", "seat,after-business", "edit,before-business",
                "edit,after-business", "apply,before-business", "apply,after-business"})
    void takeoverEndsWithoutReplayingBusinessOrRegressingPhase(String mode,String stage) throws Exception {
        var initial = create("seat".equals(mode) ? "seat" : "edit");
        var input = "apply".equals(mode) ? action(action(initial,"first-a"),"load") : initial;
        String verb = switch (mode) { case "apply" -> "apply"; case "edit" -> "first-a"; default -> "race"; };
        var expectedBefore = facts(input);
        var pause = new Pause(stage, input.activityId());
        var stale = new ActivityDemoService(jdbc,data,tx,activities,pause);
        var background = Executors.newSingleThreadExecutor();
        try {
            var abandoned = background.submit(() -> stale.action(OWNER,input.activityId(),input.roundId(),verb));
            assertTrue(pause.entered.await(12,TimeUnit.SECONDS),"The old task never reached the requested failure point");
            long id = input.activityId();
            var busy = stored(id);
            assertTrue(Set.of("racing","saving","applying").contains(busy.phase()));
            assertEquals(busy.phase(),nextWindow.current(OWNER,id).phase());
            conflict(() -> action(input,"end"));
            assertEquals(busy,stored(id),"A concurrent window must not write while the original holder lives");
            var atCut = facts(input);
            if ("before-business".equals(stage)) {
                assertEquals(expectedBefore,atCut);
            } else if ("seat".equals(mode)) {
                assertEquals(2,atCut.participants());
                assertTrue(atCut.names().contains("已报名同学"));
                assertTrue(atCut.names().contains("同学甲") ^ atCut.names().contains("同学乙"));
                assertEquals(expectedBefore.version(),atCut.version());
            } else {
                assertEquals(expectedBefore.version()+1,atCut.version(),"Exactly one edit had already committed");
                assertEquals("G328",atCut.location());
                assertEquals("apply".equals(mode) ? 200 : 100,atCut.capacity());
            }
            cut(id,pause.holder.get());
            var recovered = nextWindow.current(OWNER,id);
            assertEquals("failed",recovered.phase());
            assertEquals(busy,stored(id),"GET must neither advance epoch nor persist recovery");
            assertEquals(atCut,facts(input),"GET must not replay the old business operation");
            assertNull(holds(id),"recovery GET leaked its check lock");
            var ended = action(input,"end");
            assertEquals("ended",ended.phase());
            assertEquals(Boolean.FALSE,ended.passed(),"capture of committed facts isn't a replay or successful rehearsal");
            if ("seat".equals(mode)) assertEquals(atCut.participants(),ended.roster().count());
            else assertEquals(new ActivityDemoService.Values(atCut.location(),atCut.capacity(),atCut.version()),ended.readback());
            var takeover = stored(id);
            assertEquals(busy.epoch()+1,takeover.epoch());
            pause.release.countDown();
            var old = assertThrows(ExecutionException.class,() -> abandoned.get(12,TimeUnit.SECONDS));
            assertEquals(409, assertInstanceOf(ActivityProblem.class,old.getCause()).status.value());
            assertEquals(takeover,stored(id),"The late response and outer error path must not change saved takeover state");
            assertEquals(atCut,facts(input),"The stale task must not execute/repeat effects after takeover");
            assertEquals("ended",nextWindow.current(OWNER,id).phase());
            assertNull(holds(id),"completed takeover must release the advisory lock");
            conflict(() -> action(input,verb));
            assertEquals(atCut,facts(input));
            var fresh = create(initial.scenario());
            var newer = action(fresh,"race");
            assertEquals("seat".equals(mode) ? "passed" : "conflict",newer.phase(),newer.error());
            if (!"seat".equals(mode)) assertEquals("passed",action(action(newer,"load"),"apply").phase());
        } finally {
            pause.release.countDown();
            background.shutdownNow();
            stale.stop();
        }
    }

    @Test void bothActorsHoldTheSharedFenceBeforeEitherBusinessWrite() throws Exception {
        var s = create("seat");
        Set<Long> sessions = ConcurrentHashMap.newKeySet();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var probing = new JdbcTemplate(data) {
            @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                var read = super.query(sql,mapper,args);
                if (sql.contains("SELECT operation_epoch FROM activity_demo_round")
                        && sql.stripTrailing().endsWith("FOR SHARE") && args.length == 4
                        && Long.valueOf(s.activityId()).equals(args[0])) {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    sessions.add(queryForObject("SELECT CONNECTION_ID()",Long.class));
                    entered.countDown();
                    Pause.await(release);
                }
                return read;
            }
        };
        var observed = new ActivityDemoService(probing,data,tx,activities);
        var background = Executors.newSingleThreadExecutor();
        try {
            var running = background.submit(() -> observed.action(OWNER,s.activityId(),s.roundId(),"race"));
            assertTrue(entered.await(12,TimeUnit.SECONDS),"Fencing serialized the actors before the business row lock");
            assertEquals(2,sessions.size(),"Two distinct MySQL transactions jointly hold the shared fence");
            assertFalse(sessions.contains(holds(s.activityId())),"Actors do not borrow the advisory lock holder's connection");
            assertEquals(1,facts(s).participants(),"Neither actor should have made its business write before this barrier");
            release.countDown();
            var result = running.get(12,TimeUnit.SECONDS);
            assertEquals("passed",result.phase(),result.error());
            assertEquals(List.of(201,409),result.racers().stream().map(DemoRound.Racer::code).sorted().toList());
            assertEquals(2,facts(s).participants());
        } finally {
            release.countDown();
            background.shutdownNow();
            observed.stop();
        }
    }

    @Test void expiredReadySeatCannotEnrollButCanEndAndExplicitlyClean() {
        var expired = create("seat");
        var control = create("seat");
        long id = expired.activityId();
        var deadline = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusMinutes(1).withNano(0);
        assertEquals(1,jdbc.update("""
                UPDATE activity SET registration_deadline=?
                WHERE id=? AND demo_scenario='seat' AND deleted_at IS NULL
                """,deadline,id));
        assertEquals(Activity.Status.CLOSED,activities.demoDetail(OWNER,id,"seat").activity().status());
        var initialFacts = facts(expired);
        assertEquals("ready", nextWindow.current(OWNER,id).phase());
        try {
            var rejected = action(expired,"race");
            assertEquals("failed",rejected.phase(),rejected.error());
            assertEquals(Boolean.FALSE,rejected.passed());
        } catch (ActivityProblem e) {
            assertEquals(409,e.status.value());
        }
        assertEquals(initialFacts,facts(expired),"Expired fixture must not be able to enroll a second person");
        var ended = action(expired,"end");
        assertEquals(id,ended.activityId());
        assertEquals("ended",ended.phase());
        assertEquals(initialFacts,facts(expired),"End retains the activity and roster");
        assertEquals("ended",nextWindow.current(OWNER,id).phase());
        var cleaned = action(ended,"cleanup");
        assertEquals(id,cleaned.activityId());
        assertEquals("cleaned",cleaned.phase());
        assertEquals(404,assertThrows(ActivityProblem.class,() -> nextWindow.current(OWNER,id)).status.value());
        assertEquals(404,assertThrows(ActivityProblem.class,() -> action(ended,"cleanup")).status.value());
        assertEquals("ready",nextWindow.current(OWNER,control.activityId()).phase());
        assertEquals(1,facts(control).participants());
    }

    @Test void successorWithStaleCleaningSnapshotCannotClaimCommittedCleanup() throws Exception {
        var s = action(create("seat"),"end");
        long id = s.activityId();
        var uncommitted = new CountDownLatch(1);
        var commitCleanup = new CountDownLatch(1);
        var claiming = new CountDownLatch(1);
        var proceedWithClaim = new CountDownLatch(1);
        var oldJdbc = new JdbcTemplate(data) {
            @Override public int update(String sql,Object... args) {
                int affected = super.update(sql,args);
                if (sql.contains("UPDATE activity_demo_round SET phase=?")
                        && args.length >= 3 && "cleaned".equals(args[0]) && Long.valueOf(id).equals(args[2])) {
                    assertEquals(1,affected);
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    uncommitted.countDown();
                    Pause.await(commitCleanup);
                }
                return affected;
            }
        };
        var windowData = new DelegatingDataSource(data) {
            @Override public Connection getConnection() throws SQLException {
                Connection c = super.getConnection();
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                            if ("prepareStatement".equals(method.getName()) && args != null && args[0] instanceof String sql
                                    && sql.contains("UPDATE activity_demo_round SET operation_epoch=?")) {
                                claiming.countDown();
                                Pause.await(proceedWithClaim);
                            }
                            try { return method.invoke(c,args); }
                            catch (InvocationTargetException e) { throw e.getCause(); }
                        });
            }
        };
        var old = new ActivityDemoService(oldJdbc,data,tx,activities);
        var takeover = new ActivityDemoService(jdbc,windowData,tx,activities);
        var background = Executors.newFixedThreadPool(2);
        try {
            var cleanup = background.submit(() -> old.action(OWNER,id,s.roundId(),"cleanup"));
            assertTrue(uncommitted.await(12,TimeUnit.SECONDS),"Expected real cleanup SQL with its transaction still open");
            var busy = stored(id);
            assertEquals("cleaning",busy.phase());
            assertEquals(1,facts(s).participants());
            Long holder = holds(id);
            assertNotNull(holder);
            cut(id,holder);
            var next = background.submit(() -> takeover.action(OWNER,id,s.roundId(),"end"));
            assertTrue(claiming.await(12,TimeUnit.SECONDS),"Next window must read cleaning and begin its claim");
            commitCleanup.countDown();
            assertEquals("cleaned",cleanup.get(12,TimeUnit.SECONDS).phase());
            var terminal = stored(id);
            assertEquals(busy.epoch(),terminal.epoch(),"Old cleanup commits its own already-claimed generation");
            assertEquals("cleaned",terminal.phase());
            proceedWithClaim.countDown();
            var error = assertThrows(ExecutionException.class,() -> next.get(12,TimeUnit.SECONDS));
            assertTrue(Set.of(404,409).contains(assertInstanceOf(ActivityProblem.class,error.getCause()).status.value()));
            assertEquals(terminal,stored(id),"Stale successor must not advance epoch/metadata or reopen a cleaned round");
            assertEquals(404,assertThrows(ActivityProblem.class,() -> nextWindow.current(OWNER,id)).status.value());
            assertNull(holds(id));
        } finally {
            commitCleanup.countDown();
            proceedWithClaim.countDown();
            background.shutdownNow();
            old.stop();
            takeover.stop();
        }
    }
}
