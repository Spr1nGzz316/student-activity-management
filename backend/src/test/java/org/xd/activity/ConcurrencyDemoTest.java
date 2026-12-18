package org.xd.activity;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.xd.activity.DemoApi.*;
import static org.xd.activity.DemoRound.*;

class ConcurrencyDemoTest {
    @TempDir Path dir;

    @Test void targetsAndIsolatedIdentityAreFailClosed() {
        assertTrue(allowed("http://race-demo-api:8085"));
        assertTrue(allowed("http://127.0.0.1:18504"));
        for (var bad : List.of("", "http://127.0.0.1:8085", "http://127.0.0.1:80",
                "http://127.0.0.1:77777", "http://api:8085", "https://example.test",
                "http://race-demo-api:8085/extra", "http://127.0.0.1:9999@host"))
            assertFalse(allowed(bad), bad);
        String demo = "jdbc:mysql://race-demo-db:3306/activity_race_demo?sslMode=REQUIRED";
        String local = "jdbc:mysql://127.0.0.1:33369/activity_race_demo";
        assertTrue(proof(true, demo, "activity_race_demo").isolatedCheck().get("isolated"));
        assertTrue(proof(true, local, "activity_race_demo").isolatedCheck().get("isolated"));
        assertThrows(ActivityProblem.class, proof(false, demo, "activity_race_demo")::isolatedCheck);
        assertThrows(ActivityProblem.class, proof(true, demo, "student_activity_management")::isolatedCheck);
        assertThrows(ActivityProblem.class, proof(true, "jdbc:mysql://db:3306/activity_race_demo", "activity_race_demo")::isolatedCheck);
        assertThrows(ActivityProblem.class, proof(true, local + "_other", "activity_race_demo")::isolatedCheck);
    }

    private ConcurrencyDemoController proof(boolean isolated, String url, String actual) {
        var jdbc = new JdbcTemplate() {
            @Override public <T> T queryForObject(String sql, Class<T> type) {
                assertEquals("SELECT DATABASE()", sql);
                return type.cast(actual);
            }
        };
        return new ConcurrencyDemoController("", "", "", isolated, url, jdbc);
    }

    @Test void verdictNeedsBothExactResponsesAndAllRosterEvidence() {
        var before = new Roster(1, 2, 1, 2, 1, List.of(SEED));
        var after = new Roster(2, 2, 2, 2, 2, List.of(SEED, A));
        var success = feedback(A, 201, 1.5, new byte[0]);
        var full = feedback(B, 409, 2, JSON.writeValueAsBytes(Map.of("message", "报名人数已满")));
        var valid = List.of(success, full);
        assertTrue(valid(before, after, valid));
        for (var roster : List.of(new Roster(3,2,2,2,2,after.names()), new Roster(2,3,2,2,2,after.names()),
                new Roster(2,2,1,2,2,after.names()), new Roster(2,2,2,3,2,after.names()),
                new Roster(2,2,2,2,1,after.names()), new Roster(2,2,2,2,2,List.of(SEED, B)),
                new Roster(2,2,2,2,2,List.of(A, B)), new Roster(2,2,2,2,2,List.of(A, SEED, B))))
            assertFalse(valid(before, roster, valid));
        assertFalse(valid(after, after, valid));
        assertFalse(valid(before, after, List.of(success, feedback(B, 201, 1, new byte[0]))));
        assertFalse(valid(before, after, List.of(feedback(A, 201, 1, " ".getBytes(UTF_8)), full)));
        var duplicate = feedback(B, 409, 1, JSON.writeValueAsBytes(Map.of("message", "该手机号已报名本场活动")));
        assertFalse(valid(before, after, List.of(success, duplicate)));
        var privateBody = feedback(B, 500, 1, JSON.writeValueAsBytes(Map.of("message", "secret 13900001234")));
        assertFalse(privateBody.reason().contains("secret"));
        assertFalse(privateBody.reason().contains("139"));
    }

    @Test void controllerRejectsExtraTargetsAndSeparatesOwners() {
        var controller = new ConcurrencyDemoController("http://127.0.0.1:18504", dir.resolve("missing").toString(),
                dir.toString(), false, "", null);
        assertEquals(401, assertThrows(ActivityProblem.class, () -> controller.current(null)).status.value());
        assertEquals(400, assertThrows(ActivityProblem.class, () -> controller.command(() -> "admin", "prepare",
                Map.of("roundId", "", "activityId", 3))).status.value());
        var failed = controller.command(() -> "admin", "prepare", Map.of("roundId", ""));
        assertEquals("failed", failed.phase());
        assertEquals(failed.roundId(), controller.current(() -> "ADMIN").roundId());
        assertEquals("idle", controller.current(() -> "another").phase());
        assertEquals(409, assertThrows(ActivityProblem.class, () -> controller.command(() -> "another", "end",
                Map.of("roundId", failed.roundId()))).status.value());
        assertEquals(503, assertThrows(ActivityProblem.class, () -> proof(false, "", "").current(() -> "admin")).status.value());
    }

    @Test void limitsWritesAndFailsClosedOnDamagedSnapshot() throws IOException {
        var file = dir.resolve("round.json");
        var api = new DemoApi("http://127.0.0.1:17001", dir.resolve("missing"));
        var round = new DemoRound(api, file);
        for (int i=0; i<24; i++) round.run("prepare", round.state().roundId());
        assertEquals(429, assertThrows(ActivityProblem.class, () -> round.run("prepare", round.state().roundId())).status.value());
        Files.writeString(file, "invalid");
        assertEquals(503, assertThrows(ActivityProblem.class, () -> new DemoRound(api, file)).status.value());
    }

    @Test void concurrentSessionsEvidenceRestartAndVerifiedCleanup() throws Exception {
        try (var api = new Fixture(dir)) {
            var round = api.open();
            var before = round.run("prepare", "");
            assertEquals("ready", before.phase(), before.error());
            assertTrue(before.baseline().matches(1));
            String id = before.roundId();
            assertEquals(409, assertThrows(ActivityProblem.class, () -> round.run("prepare", "")).status.value());
            assertEquals(before, round.run("roster", id));
            var restored = api.open();
            assertEquals(before, restored.state());
            var race = CompletableFuture.supplyAsync(() -> restored.run("race", id));
            assertTrue(api.arrived.await(4, TimeUnit.SECONDS), "两份报名必须都先发出，不能串行等待");
            assertEquals(2, api.actors.size());
            assertEquals(409, assertThrows(ActivityProblem.class, () -> restored.run("end", id)).status.value());
            assertEquals(409, assertThrows(ActivityProblem.class, () -> restored.run("race", id)).status.value());
            api.respond.countDown();
            State result = race.get(5, TimeUnit.SECONDS);
            assertEquals("passed", result.phase(), result.error());
            assertTrue(result.passed());
            assertFalse(api.deleted);
            assertEquals(List.of("prepare", "seed", "race", "response", "response", "verify"),
                    result.events().stream().map(Event::step).toList());
            assertTrue(result.racers().stream().allMatch(r -> r.ms() >= 0));
            assertEquals(result, api.open().state());
            String persisted = Files.readString(api.file);
            for (String hidden : List.of("ACTIVITY_SESSION", "139000", "fixture-password", "private-code", "maskedPhone"))
                assertFalse(persisted.contains(hidden));
            assertEquals(409, assertThrows(ActivityProblem.class, () -> restored.run("race", id)).status.value());
            api.wrongMarker = true;
            var refused = restored.run("end", id);
            assertTrue(refused.passed());
            assertEquals("passed", refused.phase());
            assertTrue(refused.cleanup().contains("未完成"));
            assertFalse(api.deleted);
            api.wrongMarker = false;
            api.activity.put("version", 3); // 清理不能使用准备阶段或发布阶段的旧版本。
            var end = restored.run("end", id);
            assertTrue(end.passed());
            assertEquals("ended", end.phase());
            assertTrue(api.deleted);
            assertEquals(3, api.deletedVersion);
            assertEquals(7, end.events().size());
            assertEquals(409, assertThrows(ActivityProblem.class, () -> restored.run("end", id)).status.value());
        }
    }

    @Test void rosterInspectionCannotRewriteOriginalEvidence() throws Exception {
        try (var api = new Fixture(dir)) {
            var round = api.open();
            var before = round.run("prepare", "");
            var recorded = Files.readAllBytes(api.file);
            api.roster.clear();
            var fresh = round.run("roster", before.roundId());
            assertEquals(0, fresh.roster().count());
            assertFalse(fresh.passed());
            assertEquals(before, round.state());
            assertArrayEquals(recorded, Files.readAllBytes(api.file));
            var blocked = round.run("race", before.roundId());
            assertEquals("failed", blocked.phase());
            assertTrue(api.actors.isEmpty());
        }
    }

    @Test void wrongIsolationProofCannotCreateOrDelete() throws Exception {
        try (var api = new Fixture(dir)) {
            api.isolated = false;
            var round = api.open();
            var failed = round.run("prepare", "");
            assertEquals("failed", failed.phase());
            assertFalse(failed.passed());
            assertTrue(failed.error().contains("独立演示数据源"));
            assertTrue(api.activity.isEmpty());
            assertFalse(api.deleted);
        }
    }

    @Test void incoherentRosterDoesNotPassEvenWithOneSuccessAndOneFull() throws Exception {
        try (var api = new Fixture(dir)) {
            var round = api.open();
            String id = round.run("prepare", "").roundId();
            api.respond.countDown();
            api.badRoster = true;
            var failed = round.run("race", id);
            assertEquals("failed", failed.phase());
            assertFalse(failed.passed());
            assertEquals(2, failed.roster().count());
            assertFalse(JSON.writeValueAsString(failed).contains("外部人员"));
            assertFalse(api.deleted);
            assertFalse(round.run("end", id).passed());
            assertTrue(api.deleted);
        }
    }

    // 仅为 HTTP 客户端的协议回归。阻塞到并发请求全部到达再响应；真实报名由双实例验收覆盖。
    static class Fixture implements AutoCloseable {
        final HttpServer server;
        final ExecutorService threads = Executors.newFixedThreadPool(4);
        final CountDownLatch arrived = new CountDownLatch(2), respond = new CountDownLatch(1);
        final Set<String> actors = ConcurrentHashMap.newKeySet();
        final Map<String, Object> activity = new ConcurrentHashMap<>();
        final List<Map<String, String>> roster = new CopyOnWriteArrayList<>();
        final Path file;
        final DemoApi api;
        volatile boolean deleted, wrongMarker, badRoster;
        volatile long deletedVersion;
        volatile boolean isolated = true;

        Fixture(Path dir) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.setExecutor(threads);
            server.start();
            file = dir.resolve("state.json");
            var secret = Files.writeString(dir.resolve("isolated"), "fixture-password");
            api = new DemoApi("http://127.0.0.1:" + server.getAddress().getPort(), secret);
        }
        DemoRound open() { return new DemoRound(api, file); }
        @Override public void close() { respond.countDown(); server.stop(0); threads.shutdownNow(); }

        void handle(HttpExchange exchange) throws IOException {
            try (var e = exchange) {
                String path = e.getRequestURI().getPath();
                String cookie = e.getRequestHeaders().getFirst("Cookie");
                String method = e.getRequestMethod();
                var bytes = e.getRequestBody().readAllBytes();
                if (path.equals("/api/auth/csrf")) {
                    if (cookie == null) {
                        cookie = "ACTIVITY_SESSION=" + UUID.randomUUID().toString().replace("-", "");
                        e.getResponseHeaders().add("Set-Cookie", cookie + "; Path=/; HttpOnly; SameSite=Lax");
                    }
                    reply(e, 200, Map.of("token", cookie.substring(cookie.indexOf('=')+1)));
                    return;
                }
                if (cookie == null || (!method.equals("GET")
                        && !cookie.equals("ACTIVITY_SESSION=" + e.getRequestHeaders().getFirst("X-CSRF-TOKEN")))) {
                    reply(e, 403, null); return;
                }
                if (path.startsWith("/api/auth/")) reply(e, 204, null);
                else if (path.endsWith("/isolated-check")) reply(e, 200, Map.of("isolated", isolated));
                else if (path.endsWith("/types")) reply(e, 200, List.of(Map.of("id",1)));
                else if (path.equals("/api/activities")) {
                    var input = JSON.readTree(bytes);
                    activity.put("id", 37); activity.put("name", input.path("name").asString());
                    activity.put("description", input.path("description").asString());
                    activity.put("capacity", 2);
                    activity.put("version", 1);
                    reply(e, 201, Map.of("activity", activity));
                } else if (path.equals("/api/activities/37/publish")) {
                    var input = JSON.readTree(bytes);
                    if (input.path("version").asLong(0) != version()) { versionConflict(e); return; }
                    activity.put("version", version() + 1);
                    activity.put("publicCode", "deadbeef".repeat(4));
                    reply(e, 200, Map.of("activity", activity));
                } else if (path.equals("/api/activities/37")) {
                    if (deleted) reply(e, 404, null);
                    else if ("DELETE".equals(method)) {
                        var input = JSON.readTree(bytes);
                        long sent = input.path("version").asLong(0);
                        if (sent != version()) { versionConflict(e); return; }
                        deletedVersion = sent;
                        deleted = true;
                        reply(e, 204, null);
                    }
                    else {
                        var current = new HashMap<>(activity);
                        current.put("registeredCount", roster.size());
                        if (wrongMarker) current.put("description", "其他活动");
                        reply(e, 200, Map.of("activity", current));
                    }
                } else if (path.equals("/api/activities/37/registrations")) {
                    reply(e, 200, Map.of("capacity", 2, "registeredCount", roster.size(), "total", roster.size(), "items", roster));
                } else if (path.startsWith("/api/public/activities/") && path.endsWith("/registrations")) {
                    var data = JSON.readTree(bytes);
                    String name = data.path("name").asString();
                    if (!name.equals(SEED)) {
                        actors.add(cookie);
                        arrived.countDown();
                        try {
                            if (!arrived.await(3, TimeUnit.SECONDS) || !respond.await(3, TimeUnit.SECONDS)) {
                                reply(e, 504, null); return;
                            }
                        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
                    }
                    if (name.equals(B)) reply(e, 409, Map.of("message", "报名人数已满"));
                    else {
                        roster.add(Map.of("name", badRoster ? "外部人员" : name,
                                "maskedPhone", "139****" + data.path("phone").asString().substring(7),
                                "college", "演示样例"));
                        reply(e, 201, null);
                    }
                } else reply(e, 404, null);
            }
        }

        private long version() { return ((Number) activity.get("version")).longValue(); }

        private static void versionConflict(HttpExchange e) throws IOException {
            reply(e, 409, Map.of("code", "ACTIVITY_VERSION_CONFLICT", "message", "活动版本已变化"));
        }

        private static void reply(HttpExchange e, int code, Object body) throws IOException {
            byte[] bytes = body == null ? new byte[0] : JSON.writeValueAsBytes(body);
            e.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) e.getResponseBody().write(bytes);
        }
    }
}
