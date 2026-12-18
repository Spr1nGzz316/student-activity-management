package org.xd.activity;

import java.time.LocalDateTime;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** 仅在运行迁移 004 的隔离 MySQL 执行；服务调用各自真实提交。 */
@SpringBootTest
class ActivityDemoIT {
    @Autowired ActivityDemoService demos;
    @Autowired ActivityService activities;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource data;
    private final Set<Long> demosCreated = new HashSet<>();
    private final Set<Long> ordinaryCreated = new HashSet<>();
    private final String owner = "admin";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ActivityDemoService.State create(String scenario) {
        var state = demos.create(owner, scenario);
        demosCreated.add(state.activityId());
        return state;
    }

    private ActivityDemoService.State action(ActivityDemoService.State state, String action) {
        return demos.action(owner,state.activityId(),state.roundId(),action);
    }

    private static void status(int expected, ExecutableTask test) {
        assertEquals(expected, assertThrows(ActivityProblem.class, test::run).status.value());
    }
    @FunctionalInterface interface ExecutableTask { void run(); }

    @AfterEach void cleanup() {
        for (long id : demosCreated) {
            try {
                var s = demos.current(owner,id);
                if (!"ended".equals(s.phase())) s = action(s,"end");
                assertEquals("cleaned",action(s,"cleanup").phase());
            } catch (ActivityProblem e) { if (e.status.value() != 404) throw e; }
        }
        for (long id : ordinaryCreated) {
            try { activities.delete(id,activities.detail(id).activity().version()); }
            catch (ActivityProblem e) { if (e.status.value() != 404) throw e; }
        }
    }

    @Test void lastSeatRunsOnSameManagedRowAndEndDoesNotClean() {
        var s = create("seat");
        long id = s.activityId();
        var reopened = demos.current("ADMIN",id);
        assertEquals(s.roundId(), reopened.roundId());
        assertEquals(1, reopened.baseline().path("count").asInt());
        assertEquals(2, reopened.baseline().path("capacity").asInt());
        assertEquals(s.roster(), reopened.roster());
        var created = activities.demoDetail(owner,id,"seat").activity();
        assertEquals(1, created.registeredCount());
        assertNull(created.publicCode());
        assertEquals(id, created.id());
        status(401, () -> demos.current("nonexistent",id));
        status(401, () -> demos.action("nonexistent",id,s.roundId(),"race"));
        status(409, () -> demos.action(owner,id,UUID.randomUUID().toString(),"race"));
        status(409, () -> action(s,"cleanup"));
        var after = action(s,"race");
        assertEquals("passed",after.phase(),after.error());
        assertEquals(List.of(201,409),after.racers().stream().map(DemoRound.Racer::code).sorted().toList());
        assertEquals(2, after.roster().total());
        assertEquals(2, activities.demoRoster(owner,id,"seat").registeredCount());
        assertEquals(2, activities.demoDetail(owner,id,"seat").activity().registeredCount());
        status(409, () -> action(s,"race"));
        var end = action(after,"end");
        assertEquals("ended",end.phase());
        assertEquals(2, activities.demoRoster(owner,id,"seat").registeredCount());
        assertEquals(2, action(end,"roster").roster().count());
        assertEquals("cleaned", action(end,"cleanup").phase());
        status(404, () -> activities.demoDetail(owner,id,"seat"));
        status(404, () -> demos.current(owner,id));
        assertEquals("cleaned", jdbc.queryForObject("SELECT phase FROM activity_demo_round WHERE activity_id=?", String.class,id));
    }

    @Test void sameVersionRequestsSaveExactlyOneThenKeepAndManuallyMergeLoserDraft() {
        for (String order : List.of("race","first-b")) {
            var s = create("edit");
            long id = s.activityId();
            var initial = activities.demoDetail(owner,id,"edit").activity();
            assertEquals("G324", initial.location());
            assertEquals(100, initial.capacity());
            var clash = action(s,order);
            assertEquals("conflict",clash.phase(),clash.error());
            assertEquals(2, clash.results().size());
            var winner = clash.results().stream().filter(x -> x.status() == 200).findFirst().orElseThrow();
            var loser = clash.results().stream().filter(ActivityDemoService.EditResult::conflict).findFirst().orElseThrow();
            if ("first-b".equals(order)) assertEquals("管理员会话乙",winner.name());
            assertEquals(409,loser.status());
            assertEquals(initial.version()+1, winner.version());
            assertEquals(loser.name(),clash.loser());
            assertEquals(clash,demos.current(owner,id));
            var beforeApply = activities.demoDetail(owner,id,"edit").activity();
            var read = action(clash,"load");
            assertEquals("review",read.phase());
            assertEquals(clash.readback(),read.latest());
            assertEquals(beforeApply,activities.demoDetail(owner,id,"edit").activity());
            var merged = action(read,"apply");
            assertEquals("passed",merged.phase(),merged.error());
            assertEquals(new ActivityDemoService.Values("G328",200,initial.version()+2),merged.readback());
            status(409, () -> action(read,"apply"));
            assertEquals("cleaned",action(action(merged,"end"),"cleanup").phase());
        }
    }

    @Test void interruptedSnapshotDoesNotReplayAndBusyLockRejectsOtherWindow() throws Exception {
        var s = create("seat");
        long id = s.activityId();
        String lock = "activity.demo.v1." + id;
        try (var c = data.getConnection()) {
            try (var q = c.prepareStatement("SELECT GET_LOCK(?,0)")) {
                q.setString(1,lock);
                try(var r = q.executeQuery()) { assertTrue(r.next()); assertEquals(1,r.getInt(1)); }
            }
            try {
                status(409, () -> action(s,"race"));
                String stored = jdbc.queryForObject("SELECT state FROM activity_demo_round WHERE activity_id=?",String.class,id);
                assertNotNull(stored);
                var interrupted = JSON.readTree(stored).deepCopy();
                ((tools.jackson.databind.node.ObjectNode)interrupted).put("phase","racing");
                jdbc.update("UPDATE activity_demo_round SET phase='racing', state=? WHERE activity_id=?",
                        JSON.writeValueAsString(interrupted),id);
                assertEquals("racing",demos.current(owner,id).phase());
            } finally {
                try(var q = c.prepareStatement("SELECT RELEASE_LOCK(?)")) { q.setString(1,lock); q.executeQuery().close(); }
            }
        }
        var recovered = demos.current(owner,id);
        assertEquals("failed", recovered.phase());
        assertTrue(recovered.error().contains("未自动"));
        assertEquals(1,activities.demoRoster(owner,id,"seat").registeredCount());
        assertEquals("racing",jdbc.queryForObject("SELECT phase FROM activity_demo_round WHERE activity_id=?",String.class,id),
                "GET must not persist recovery");
        assertEquals("failed",action(recovered,"race").phase());
        assertEquals(1,activities.demoRoster(owner,id,"seat").registeredCount());
        status(409, () -> action(recovered,"race"));
    }

    @Test void ordinaryRowCannotBeTargeted() {
        LocalDateTime t = LocalDateTime.now().plusDays(3).withNano(0);
        var request = new Activity.Form("方案 B 普通活动验收 " + UUID.randomUUID().toString().substring(0,8),
                activities.types().get(0).id(),"普通活动回归",t,t.plusHours(2),"G123",t.minusHours(1),
                5,null,null,List.of(),null);
        var activity = activities.create(owner,request,List.of()).activity();
        ordinaryCreated.add(activity.id());
        status(404, () -> demos.current(owner,activity.id()));
        status(404, () -> demos.action(owner,activity.id(),UUID.randomUUID().toString(),"cleanup"));
        assertEquals(activity,activities.detail(activity.id()).activity());
    }
}

