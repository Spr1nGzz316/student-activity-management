package org.xd.activity;

import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.xd.activity.Activity.*;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real MySQL, distinct committed transactions, isolated test-only data. */
@SpringBootTest
class ActivityDemoBoundaryIT {
    @Autowired ActivityService activities;
    @Autowired ActivityController controller;
    @Autowired PublicActivityController publicController;
    @Autowired CheckinController checkinController;
    @Autowired JdbcTemplate jdbc;
    private final Map<Long, String> own = new HashMap<>();
    private String another;
    private MockMvc web;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @BeforeEach void prepare() {
        another = "audit-owner-" + UUID.randomUUID().toString().substring(0, 12);
        jdbc.update("INSERT INTO administrator(username,password_hash,display_name) VALUES (?,?,?)",
                another, "not-a-login-hash", "边界测试");
        web = MockMvcBuilders.standaloneSetup(controller, publicController, checkinController)
                .setControllerAdvice(new ActivityErrors()).build();
    }

    @AfterEach void cleanup() {
        for (var e : own.entrySet()) {
            try {
                if (e.getValue() == null) activities.delete(e.getKey(), activities.detail(e.getKey()).activity().version());
                else activities.deleteDemo("admin", e.getKey(), e.getValue(),
                        activities.demoDetail("admin", e.getKey(), e.getValue()).activity().version());
            } catch (ActivityProblem x) { if (x.status.value() != 404) throw x; }
        }
        jdbc.update("DELETE FROM administrator WHERE username=? AND display_name='边界测试'", another);
    }

    private Activity demo(String mode) {
        var a = activities.createDemo("admin", mode).activity();
        own.put(a.id(), mode);
        return a;
    }

    private Form options(String name, String location, int capacity, Long version) {
        var start = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plusDays(2).withNano(0);
        return new Form(name, activities.types().get(0).id(), "边界测试", start, start.plusHours(1), location,
                start.minusHours(1), capacity, null, null, List.of(), version);
    }

    private Activity formal() {
        var a = activities.create("admin", options("正式边界测试 " + UUID.randomUUID(), "原地址", 8, null),
                List.of()).activity();
        own.put(a.id(), null);
        return a;
    }

    private static void missing(Runnable action) {
        assertEquals(404, assertThrows(ActivityProblem.class, action::run).status.value());
    }

    @Test void markedSeatIsTheSameOwnedManagementRowAndHasNoPublicLink() throws Exception {
        var seat = demo("seat");
        String path = "/api/activities/" + seat.id();
        assertEquals(Status.OPEN, seat.status());
        assertNull(seat.publicCode());
        assertNotNull(seat.publishedAt());
        assertEquals(2, seat.capacity());
        assertEquals(1, seat.registeredCount());
        web.perform(get(path).principal(() -> "admin"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.activity.id").value(seat.id()))
                .andExpect(jsonPath("$.activity.demoScenario").value("seat"))
                .andExpect(jsonPath("$.activity.publicCode").doesNotExist());
        web.perform(get(path + "/registrations").principal(() -> "admin"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].name").value("已报名同学"));
        web.perform(get(path).principal(() -> another)).andExpect(status().isNotFound());
        web.perform(get(path + "/registrations").principal(() -> another)).andExpect(status().isNotFound());
        web.perform(get(path + "/checkin").principal(() -> "admin")).andExpect(status().isNotFound());
        missing(() -> activities.detail(seat.id()));
        missing(() -> activities.publish(seat.id(), new Publication(null, seat.version())));
        missing(() -> activities.delete(seat.id(), seat.version()));
        missing(() -> activities.edit(seat.id(), options(seat.name(), "不能改", 100, seat.version()), List.of()));
        var q = new Search(seat.name(), null, null, null, null, 1);
        assertEquals(seat.id(), activities.search(q, "admin").items().get(0).id());
        assertEquals(1, activities.search(q, "admin").total());
        assertEquals(0, activities.search(q, another).total());
        assertEquals(0, activities.search(q).total());
        // 旧版本也无法在已标记的任何活动上产生公开码：数据库本身拒绝。
        String forbiddenCode = UUID.randomUUID().toString().replace("-", "");
        var rejected = assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE activity SET public_code=? WHERE id=?", forbiddenCode, seat.id()));
        var sql = assertInstanceOf(SQLException.class, rejected.getMostSpecificCause());
        assertEquals(3819, sql.getErrorCode(), "must fail at the MySQL CHECK guard");
        missing(() -> activities.publicDetail(forbiddenCode));
        assertNull(activities.managedDetail(seat.id(), "admin").activity().publicCode());
    }

    @Test void forgedMarkerAndNormalVersusDemoMutationsRemainSeparate() throws Exception {
        var form = options("普通活动伪造测试 " + UUID.randomUUID(), "不应改变", 15, null);
        var node = JSON.valueToTree(form);
        ((tools.jackson.databind.node.ObjectNode) node).put("demoScenario", "seat");
        var response = web.perform(post("/api/activities").principal(() -> "admin")
                .contentType(APPLICATION_JSON).content(JSON.writeValueAsBytes(node))).andReturn();
        // 普通 API 可以忽略未知字段，或者拒绝它；无论哪种处理都不能生成演示活动。
        if (response.getResponse().getStatus() == 201) {
            long id = JSON.readTree(response.getResponse().getContentAsByteArray()).path("activity").path("id").asLong(0);
            own.put(id, null);
            assertNull(activities.managedDetail(id, "admin").activity().demoScenario());
        } else {
            assertEquals(400, response.getResponse().getStatus());
        }
        var ordinary = formal();
        var changed = options("酌情改名", "G328", 200, ordinary.version());
        missing(() -> activities.demoDetail("admin", ordinary.id(), "edit"));
        missing(() -> activities.editDemo("admin", ordinary.id(), changed));
        missing(() -> activities.registerDemo("admin", ordinary.id(),
                new Registration("同学甲", "13900000002", "演示样例")));
        missing(() -> activities.deleteDemo("admin", ordinary.id(), "seat", ordinary.version()));
        assertEquals(ordinary, activities.detail(ordinary.id()).activity());
    }

    @Test void seatTasksUseOrdinaryCapacityTransactionAndRejectOthersOrInventedInput() throws Exception {
        var seat = demo("seat");
        var left = new Registration("同学甲", "13900000002", "演示样例");
        var right = new Registration("同学乙", "13900000003", "演示样例");
        missing(() -> activities.registerDemo(another, seat.id(), left));
        assertEquals(400, assertThrows(ActivityProblem.class, () -> activities.registerDemo("admin", seat.id(),
                new Registration("外部输入", "13900000006", "非演示"))).status.value());
        var gate = new CyclicBarrier(2);
        var threads = Executors.newFixedThreadPool(2);
        List<Future<String>> outcomes = new ArrayList<>();
        try {
            for (var racer : List.of(left,right)) outcomes.add(threads.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                try { activities.registerDemo("admin", seat.id(), racer); return racer.name(); }
                catch (ActivityProblem p) {
                    assertEquals(409, p.status.value());
                    assertEquals("报名人数已满", p.getMessage());
                    return "full";
                }
            }));
            var first = outcomes.get(0).get(15, TimeUnit.SECONDS);
            var second = outcomes.get(1).get(15, TimeUnit.SECONDS);
            assertNotEquals(first, second);
            assertTrue(first.equals("full") || second.equals("full"));
            var roster = activities.managedRoster(seat.id(), "admin", "", 1, null);
            assertEquals(2, roster.total());
            assertEquals(Set.of("已报名同学", first.equals("full") ? second : first),
                    new HashSet<>(roster.items().stream().map(Participant::name).toList()));
            var row = activities.managedDetail(seat.id(), "admin").activity();
            assertEquals(2, row.registeredCount());
            assertEquals(seat.version(), row.version());
        } finally { threads.shutdownNow(); }
    }

    @Test void editAndCleanupCheckExactOwnerScenarioAndVersion() throws Exception {
        var edit = demo("edit");
        var patch = options("不得改名", "G328", 200, edit.version());
        assertEquals("G324", edit.location());
        assertEquals(100, edit.capacity());
        missing(() -> activities.editDemo(another, edit.id(), patch));
        missing(() -> activities.deleteDemo("admin", edit.id(), "seat", edit.version()));
        missing(() -> activities.deleteDemo(another, edit.id(), "edit", edit.version()));
        var saved = activities.editDemo("admin", edit.id(), patch).activity();
        assertEquals("G328", saved.location());
        assertEquals(200, saved.capacity());
        assertEquals(edit.name(), saved.name());
        assertEquals(edit.startTime(), saved.startTime());
        assertNull(saved.publicCode());
        assertEquals("edit", saved.demoScenario());
        assertEquals(edit.version() + 1, saved.version());
        assertEquals("ACTIVITY_VERSION_CONFLICT", assertThrows(ActivityProblem.class,
                () -> activities.deleteDemo("admin", edit.id(), "edit", edit.version())).code);
        activities.deleteDemo("admin", edit.id(), "edit", saved.version());
        missing(() -> activities.managedDetail(edit.id(), "admin"));
        var normal = formal();
        var published = activities.publish(normal.id(), new Publication(null, normal.version())).activity();
        assertNotNull(published.publicCode());
        assertNull(activities.publicDetail(published.publicCode()).activity().demoScenario());
        // 正式报名继续经过公开接口，输入校验优先级也不因演示而变化。
        var signup = "/api/public/activities/" + published.publicCode() + "/registrations";
        web.perform(post(signup).contentType(APPLICATION_JSON).content(JSON.writeValueAsBytes(
                new Registration("普通报名人", "13900000020", "测试学院")))).andExpect(status().isCreated());
        var nonexistent = "/api/public/activities/" + UUID.randomUUID().toString().replace("-", "") + "/registrations";
        web.perform(post(nonexistent).contentType(APPLICATION_JSON).content(JSON.writeValueAsBytes(
                new Registration("", "13900000020", "测试学院")))).andExpect(status().isBadRequest());
    }
}
