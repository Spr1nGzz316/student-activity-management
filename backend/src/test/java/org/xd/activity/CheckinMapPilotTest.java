package org.xd.activity;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class CheckinMapPilotTest {
    private static final Instant NOW = Instant.parse("2026-12-15T15:55:00Z");
    private static final String KEY = "FakeWebKeyForTestsOnly1234";
    private static final String SECURITY = "FakeSecurityCodeForTestsOnly5678";
    private static final String FIRST = "138889f8-86db-4336-8926-40800371a5fc";
    private static final String SECOND = "321587bd-102f-43e7-a90a-a40d7f42e583";
    private static final String CONFIG = "/__checkin-map/config";
    private static final String SEARCH = "/_AMapService/v5/place/text";
    private static final String SEARCH_V3 = "/_AMapService/v3/place/text";
    private static final String CONVERT = "/_AMapService/v3/assistant/coordinate/convert";
    @TempDir Path dir;
    private Path config, usage;
    private CheckinMapPilot pilot;
    private final AtomicReference<URI> uri = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>("{\"status\":\"1\",\"infocode\":\"10000\"}");

    private static final class MutableClock extends Clock {
        private Instant time;
        MutableClock(Instant time) { this.time = time; }
        void advance(long seconds) { time = time.plusSeconds(seconds); }
        void advanceMillis(long millis) { time = time.plusMillis(millis); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
        @Override public Instant instant() { return time; }
    }

    @BeforeEach void setup() throws Exception {
        config = dir.resolve("pilot");
        usage = Files.createDirectory(dir.resolve("usage"));
        pilot = instance(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private CheckinMapPilot instance(Clock clock) {
        return new CheckinMapPilot(config, usage, clock,
                request -> { uri.set(request); return body.get(); });
    }

    private void activate(Instant expires) throws Exception {
        activate(Long.toString(expires.getEpochSecond()), FIRST, "admin");
    }

    private void activate(String mode, String generation, String admin) throws Exception {
        Files.writeString(config, String.join("\n", mode, generation, admin, KEY, SECURITY) + "\n");
    }

    private MockHttpServletRequest browser(String path, String method, Map<String, String> query) {
        var request = new MockHttpServletRequest(method, path);
        request.setSecure(true);
        request.setUserPrincipal(() -> "admin");
        request.addHeader("Sec-Fetch-Site", "same-origin");
        request.addHeader("Cookie", "ACTIVITY_SESSION=must-not-leave-site");
        request.setQueryString("present");
        query.forEach(request::addParameter);
        return request;
    }

    @Test void disabledExpiredInvalidAndRemovedFailClosed() throws Exception {
        var request = browser(CONFIG, "GET", Map.of());
        assertEquals(204, pilot.config(request).getStatusCode().value());
        activate(NOW.minusSeconds(1));
        assertEquals(204, pilot.config(request).getStatusCode().value());
        activate(NOW.plusSeconds(14401));
        assertEquals(204, pilot.config(request).getStatusCode().value());
        Files.writeString(config, "nonsense");
        assertEquals(204, pilot.config(request).getStatusCode().value());
        activate(NOW.plusSeconds(60));
        assertEquals(Map.of("webKey", KEY), pilot.config(request).getBody());
        assertNull(pilot.config(browser(CONFIG, "HEAD", Map.of())).getBody());
        Files.delete(config);
        assertEquals(204, pilot.config(request).getStatusCode().value());
        assertEquals(404, pilot.proxy(browser(SEARCH, "GET", Map.of("keywords","校园"))).getStatusCode().value());
        assertNull(uri.get());
    }

    @Test void rejectsCrossOriginInsecureHeadAndUnlistedPathBeforeEgress() throws Exception {
        activate(NOW.plusSeconds(60));
        var cross = new MockHttpServletRequest("GET", SEARCH);
        cross.setSecure(true);
        cross.addHeader("Sec-Fetch-Site", "cross-site");
        assertEquals(403, pilot.proxy(cross).getStatusCode().value());
        assertEquals(403, pilot.config(cross).getStatusCode().value());
        var insecure = browser(SEARCH, "GET", Map.of("keywords","校园"));
        insecure.setSecure(false);
        assertEquals(403, pilot.proxy(insecure).getStatusCode().value());
        assertEquals(405, pilot.proxy(browser(SEARCH, "HEAD", Map.of())).getStatusCode().value());
        assertEquals(404, pilot.proxy(browser("/_AMapService/v3/geocode/regeo", "GET", Map.of())).getStatusCode().value());
        assertNull(uri.get());
    }

    @Test void reconstructsFixedUpstreamAndOnlyReturnsParsedJsonOrSafeJsonp() throws Exception {
        activate(NOW.plusSeconds(60));
        var request = browser(SEARCH, "GET", Map.of("keywords","测试 & 地点","key","caller",
                "jscode","caller-secret","callback","amap_1","output","xml","url","https://example.com"));
        var reply = pilot.proxy(request);
        assertEquals(200, reply.getStatusCode().value());
        assertEquals("amap_1({\"status\":\"1\",\"infocode\":\"10000\"});", reply.getBody());
        assertEquals("no-store", reply.getHeaders().getFirst("Cache-Control"));
        String target = uri.get().toASCIIString();
        assertEquals("restapi.amap.com", uri.get().getHost());
        assertEquals("/v5/place/text", uri.get().getPath());
        assertTrue(target.contains("%26"));
        assertTrue(target.contains("key=" + KEY));
        assertTrue(target.contains("jscode=" + SECURITY));
        for (String disallowed : new String[]{"caller","callback=","example.com","ACTIVITY_SESSION","output=xml"})
            assertFalse(target.contains(disallowed));
        body.set("{\"data\":\"" + SECURITY + "\"}");
        assertEquals(502, pilot.proxy(request).getStatusCode().value());
        body.set("{\"status\":\"1\"}; alert(1)");
        assertEquals(502, pilot.proxy(request).getStatusCode().value());
        body.set("externalCallback({\"status\":\"1\"})");
        assertEquals(502, pilot.proxy(request).getStatusCode().value());
    }

    @Test void rejectsMultipleCoordinatesInvalidCallbacksAndDuplicateParameters() throws Exception {
        activate(NOW.plusSeconds(60));
        assertEquals(400, pilot.proxy(browser(CONVERT, "GET", Map.of("locations","108,34|109,35"))).getStatusCode().value());
        assertEquals(400, pilot.proxy(browser(SEARCH, "GET", Map.of("keywords","校园","callback","a);alert(1)"))).getStatusCode().value());
        var duplicate = browser(SEARCH, "GET", Map.of("keywords","校园"));
        duplicate.addParameter("keywords", "其他");
        assertEquals(400, pilot.proxy(duplicate).getStatusCode().value());
        assertNull(uri.get());
        assertEquals(200, pilot.proxy(browser(CONVERT, "GET", Map.of("locations","108.11,34.22","coordsys","gps"))).getStatusCode().value());
    }

    @Test void appliesSeparateGlobalBudgetsToConfigAndUpstream() throws Exception {
        activate(NOW.plusSeconds(60));
        var configReq = browser(CONFIG,"GET",Map.of());
        for (int i = 0; i < 4; i++) assertEquals(200, pilot.config(configReq).getStatusCode().value());
        assertEquals(429, pilot.config(configReq).getStatusCode().value());
        var req = browser(SEARCH,"GET",Map.of("keywords","校园"));
        var v3 = browser(SEARCH_V3,"GET",Map.of("keywords","校园"));
        for (int i = 0; i < 6; i++) assertEquals(200, pilot.proxy(i % 2 == 0 ? req : v3).getStatusCode().value());
        uri.set(null);
        assertEquals(429, pilot.proxy(req).getStatusCode().value());
        assertNull(uri.get());
        var convert = browser(CONVERT, "GET", Map.of("locations","108,34"));
        for (int i = 0; i < 120; i++) assertEquals(200, pilot.proxy(convert).getStatusCode().value());
        assertEquals(429, pilot.proxy(convert).getStatusCode().value());
    }

    @Test void exhaustedProcessBudgetDoesNotBlockNextOpening() throws Exception {
        var now = new MutableClock(NOW.minusSeconds(12 * 3600));
        pilot = instance(now);
        activate(now.instant().plusSeconds(3600));
        var configReq = browser(CONFIG, "GET", Map.of());
        var searchReq = browser(SEARCH, "GET", Map.of("keywords", "校园"));
        var convertReq = browser(CONVERT, "GET", Map.of("locations", "108,34"));
        for (int round = 0; round < 5; round++) {
            for (int i = 0; i < 3; i++) assertEquals(200, pilot.config(configReq).getStatusCode().value());
            for (int i = 0; i < 6; i++) assertEquals(200, pilot.proxy(searchReq).getStatusCode().value());
            for (int i = 0; i < 12; i++) assertEquals(200, pilot.proxy(convertReq).getStatusCode().value());
            now.advance(61);
        }
        Files.delete(config);
        now.advance(3600);
        activate(Long.toString(now.instant().plusSeconds(3600).getEpochSecond()), SECOND, "admin");
        assertEquals(SECOND, pilot.config(browser(CONFIG, "HEAD", Map.of())).getHeaders().getFirst("X-Map-Generation"));
        assertAll(
                () -> assertEquals(200, pilot.config(configReq).getStatusCode().value(), "reopened config"),
                () -> assertEquals(200, pilot.proxy(searchReq).getStatusCode().value(), "reopened search")
        );
    }

    @Test void authenticatesNamedAdminAndHeadDoesNotWriteOrConsume() throws Exception {
        activate("continuous", FIRST, "admin");
        var head = browser(CONFIG, "HEAD", Map.of());
        var get = browser(CONFIG, "GET", Map.of());
        var search = browser(SEARCH, "GET", Map.of("keywords","校园"));
        head.setUserPrincipal(null);
        search.setUserPrincipal(null);
        assertEquals(401, pilot.config(head).getStatusCode().value());
        assertEquals(401, pilot.proxy(search).getStatusCode().value());
        for (var request : new MockHttpServletRequest[] { head, get, search }) request.setUserPrincipal(() -> "other");
        assertEquals(403, pilot.config(head).getStatusCode().value());
        assertEquals(403, pilot.config(get).getStatusCode().value());
        assertEquals(403, pilot.proxy(search).getStatusCode().value());
        assertNull(uri.get());
        head.setUserPrincipal(() -> "admin");
        get.setUserPrincipal(() -> "admin");
        for (int i = 0; i < 65; i++) {
            var status = pilot.config(head);
            assertEquals(200, status.getStatusCode().value());
            assertEquals(FIRST, status.getHeaders().getFirst("X-Map-Generation"));
            assertNull(status.getBody());
        }
        try (var files = Files.list(usage)) { assertEquals(0, files.count()); }
        for (int i = 0; i < 4; i++) {
            var result = pilot.config(get);
            assertEquals(FIRST, result.getHeaders().getFirst("X-Map-Generation"));
            assertEquals(Map.of("webKey", KEY), result.getBody());
        }
        assertEquals(429, pilot.config(get).getStatusCode().value());
        assertEquals(200, pilot.config(head).getStatusCode().value());
        assertEquals(FIRST, pilot.config(head).getHeaders().getFirst("X-Map-Generation"));
    }

    @Test void dailyCapsPersistAcrossSameDayReopenAdministratorChangeAndProcessReplacement() throws Exception {
        var now = new MutableClock(Instant.parse("2026-12-15T15:30:00Z"));
        var midnight = Instant.parse("2026-12-15T16:00:00Z");
        pilot = instance(now);
        activate("continuous", FIRST, "admin");
        var configReq = browser(CONFIG, "GET", Map.of());
        var searchReq = browser(SEARCH, "GET", Map.of("keywords", "校园"));
        var convertReq = browser(CONVERT, "GET", Map.of("locations", "108,34"));
        for (int i = 0; i < 10; i++) {
            for (int j = 0; j < 3; j++) assertEquals(200, pilot.config(configReq).getStatusCode().value());
            for (int j = 0; j < 6; j++) assertEquals(200, pilot.proxy(searchReq).getStatusCode().value());
            for (int j = 0; j < 24; j++) assertEquals(200, pilot.proxy(convertReq).getStatusCode().value());
            now.advance(61);
        }
        Files.delete(config);
        assertEquals(204, pilot.config(configReq).getStatusCode().value());
        assertEquals(404, pilot.proxy(searchReq).getStatusCode().value());
        activate("continuous", SECOND, "other");
        pilot = instance(now);
        assertEquals(403, pilot.config(configReq).getStatusCode().value());
        for (var request : new MockHttpServletRequest[] { configReq, searchReq, convertReq })
            request.setUserPrincipal(() -> "other");
        long untilMidnight = Duration.between(now.instant(), midnight).toSeconds();
        for (var response : new org.springframework.http.ResponseEntity<?>[] {
                pilot.config(configReq), pilot.proxy(searchReq), pilot.proxy(convertReq) }) {
            assertEquals(429, response.getStatusCode().value());
            assertEquals(Long.toString(untilMidnight), response.getHeaders().getFirst("Retry-After"));
        }
        now.advance(untilMidnight);
        assertEquals(200, pilot.config(configReq).getStatusCode().value());
        assertEquals(200, pilot.proxy(searchReq).getStatusCode().value());
        assertEquals(200, pilot.proxy(convertReq).getStatusCode().value());
        assertEquals(SECOND, pilot.config(configReq).getHeaders().getFirst("X-Map-Generation"));
        String ledger = Files.readString(usage.resolve("budget.log"));
        for (String sensitive : new String[]{ KEY, SECURITY, FIRST, SECOND, "other", "108,34" })
            assertFalse(ledger.contains(sensitive));
    }

    @Test void minuteWindowSurvivesMidnightAndRestartAndRejectsClockRollback() throws Exception {
        var now = new MutableClock(Instant.parse("2026-12-15T15:59:59.500Z"));
        pilot = instance(now);
        activate("continuous", FIRST, "admin");
        var search = browser(SEARCH, "GET", Map.of("keywords", "校园"));
        for (int i = 0; i < 6; i++) assertEquals(200, pilot.proxy(search).getStatusCode().value());
        now.advance(1);
        pilot = instance(now);
        var limited = pilot.proxy(search);
        assertEquals(429, limited.getStatusCode().value());
        assertEquals("59", limited.getHeaders().getFirst("Retry-After"));
        now.advanceMillis(58_999);
        assertEquals(429, pilot.proxy(search).getStatusCode().value());
        now.advanceMillis(1);
        assertEquals(200, pilot.proxy(search).getStatusCode().value());
        now.advance(-61);
        assertEquals(429, pilot.proxy(search).getStatusCode().value());
    }

    @Test void conversionBurstCanUse120RequestsButCannotResetAtMidnightEarly() throws Exception {
        var now = new MutableClock(Instant.parse("2026-12-15T15:59:59.500Z"));
        pilot = instance(now);
        activate("continuous", FIRST, "admin");
        var request = browser(CONVERT, "GET", Map.of("locations", "108,34", "coordsys", "gps"));
        for (int i = 0; i < 120; i++) assertEquals(200, pilot.proxy(request).getStatusCode().value());
        now.advance(1);
        pilot = instance(now);
        var blocked = pilot.proxy(request);
        assertEquals(429, blocked.getStatusCode().value());
        assertEquals("59", blocked.getHeaders().getFirst("Retry-After"));
        now.advance(59);
        assertEquals(200, pilot.proxy(request).getStatusCode().value());
    }

    @Test void concurrentRequestsCannotExceedPerKindWindowsAcrossControllerInstances() throws Exception {
        var hits = new AtomicInteger();
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var first = new CheckinMapPilot(config, usage, clock, target -> { hits.incrementAndGet(); return body.get(); });
        var second = new CheckinMapPilot(config, usage, clock, target -> { hits.incrementAndGet(); return body.get(); });
        activate("continuous", FIRST, "admin");
        var pool = Executors.newFixedThreadPool(12);
        var futures = new ArrayList<Future<Integer>>();
        try {
            for (int i = 0; i < 60; i++) {
                var server = i % 2 == 0 ? first : second;
                int kind = i % 3;
                futures.add(pool.submit(() -> switch (kind) {
                    case 0 -> server.config(browser(CONFIG, "GET", Map.of())).getStatusCode().value();
                    case 1 -> server.proxy(browser(SEARCH, "GET", Map.of("keywords", "校园"))).getStatusCode().value();
                    default -> server.proxy(browser(CONVERT, "GET", Map.of("locations", "108,34"))).getStatusCode().value();
                }));
            }
            int[] accepted = new int[3];
            for (int i = 0; i < futures.size(); i++) {
                int status = futures.get(i).get(10, TimeUnit.SECONDS);
                if (status == 200) accepted[i % 3]++;
                else assertEquals(429, status);
            }
            assertArrayEquals(new int[] { 4, 6, 20 }, accepted);
            assertEquals(26, hits.get());
        } finally { pool.shutdownNow(); }
    }

    @Test void distinctJavaProcessesShareDurableQuota() throws Exception {
        Process first = workerProcess(), second = workerProcess();
        try {
            assertEquals(6, accepted(first) + accepted(second));
            var restarted = workerProcess();
            try { assertEquals(0, accepted(restarted)); }
            finally { if (restarted.isAlive()) restarted.destroyForcibly(); }
        } finally {
            if (first.isAlive()) first.destroyForcibly();
            if (second.isAlive()) second.destroyForcibly();
        }
    }

    private Process workerProcess() throws Exception {
        var bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = Files.isRegularFile(bin.resolve("java.exe")) ? bin.resolve("java.exe") : bin.resolve("java");
        var mainClasses = Path.of(CheckinMapBudget.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var testClasses = Path.of(BudgetWorker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return new ProcessBuilder(java.toString(), "-cp", mainClasses + File.pathSeparator + testClasses,
                BudgetWorker.class.getName(), usage.toString(), NOW.toString()).start();
    }

    private int accepted(Process worker) throws Exception {
        assertTrue(worker.waitFor(15, TimeUnit.SECONDS), "quota worker did not exit");
        assertEquals(0, worker.exitValue());
        return Integer.parseInt(new String(worker.getInputStream().readAllBytes(), StandardCharsets.US_ASCII).strip());
    }

    public static class BudgetWorker {
        public static void main(String[] args) {
            var ledger = new CheckinMapBudget(Path.of(args[0]), Clock.fixed(Instant.parse(args[1]), ZoneOffset.UTC));
            int accepted = 0;
            for (int i = 0; i < 8; i++) {
                int status = ledger.take(CheckinMapBudget.Kind.SEARCH).status();
                if (status == 200) accepted++;
                else if (status != 429) System.exit(1);
            }
            System.out.println(accepted);
        }
    }

    @Test void timedAndContinuousModesValidateAtBoundaryAndAfterRestart() throws Exception {
        var now = new MutableClock(NOW);
        var head = browser(CONFIG, "HEAD", Map.of());
        for (long duration : new long[]{ 2700, 7200, 14400 }) {
            activate(now.instant().plusSeconds(duration));
            pilot = instance(now);
            assertEquals(200, pilot.config(head).getStatusCode().value());
        }
        now.advance(14400);
        assertEquals(204, pilot.config(head).getStatusCode().value());
        activate("cont", FIRST, "admin");
        assertEquals(204, pilot.config(head).getStatusCode().value());
        activate("continuous", "1-2-3-4-5", "admin");
        assertEquals(204, pilot.config(head).getStatusCode().value());
        activate("continuous", FIRST, "bad name");
        assertEquals(204, pilot.config(head).getStatusCode().value());
        activate("continuous", SECOND, "admin");
        now.advance(7 * 86400);
        pilot = instance(now);
        assertEquals(SECOND, pilot.config(head).getHeaders().getFirst("X-Map-Generation"));
        Files.delete(config);
        assertEquals(204, pilot.config(head).getStatusCode().value());
    }

    @Test void missingOrCorruptUsageStorageCannotSendUpstreamOrDiscloseKey() throws Exception {
        activate("continuous", FIRST, "admin");
        var missing = new CheckinMapPilot(config, usage.resolve("missing"), Clock.fixed(NOW, ZoneOffset.UTC),
                target -> { uri.set(target); return body.get(); });
        var head = browser(CONFIG, "HEAD", Map.of());
        var get = browser(CONFIG, "GET", Map.of());
        var search = browser(SEARCH, "GET", Map.of("keywords","校园"));
        assertEquals(204, missing.config(head).getStatusCode().value());
        assertEquals(204, missing.config(get).getStatusCode().value());
        assertEquals(404, missing.proxy(search).getStatusCode().value());
        Files.writeString(usage.resolve("budget.log"), "corrupt");
        assertEquals(503, pilot.config(get).getStatusCode().value());
        assertEquals(503, pilot.proxy(search).getStatusCode().value());
        assertEquals("corrupt", Files.readString(usage.resolve("budget.log")));
        assertNull(uri.get());
    }

    @Test void httpRoutesExposeOnlyTheirExpectedHeadersAndRecoveryCodes() throws Exception {
        activate("continuous", FIRST, "admin");
        var web = MockMvcBuilders.standaloneSetup(pilot).build();
        web.perform(get(CONFIG).secure(true).header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        web.perform(head(CONFIG).secure(true).principal(() -> "other").header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isForbidden());
        web.perform(head(CONFIG).secure(true).principal(() -> "admin").header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isOk()).andExpect(header().string("X-Map-Generation", FIRST))
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(content().string(""));
        for (int i = 0; i < 4; i++) web.perform(get(CONFIG).secure(true).principal(() -> "admin")
                        .header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isOk()).andExpect(header().string("X-Map-Generation", FIRST))
                .andExpect(content().string("{\"webKey\":\"" + KEY + "\"}"));
        web.perform(get(CONFIG).secure(true).principal(() -> "admin").header("Sec-Fetch-Site", "same-origin"))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "60"))
                .andExpect(content().string(""));
        web.perform(get(SEARCH).secure(true).principal(() -> "admin").header("Sec-Fetch-Site", "same-origin")
                        .queryParam("keywords", "校园"))
                .andExpect(status().isOk()).andExpect(content().string(body.get()));
        Files.delete(config);
        web.perform(get(SEARCH).secure(true).principal(() -> "admin").header("Sec-Fetch-Site", "same-origin")
                        .queryParam("keywords", "校园"))
                .andExpect(status().isNotFound());
    }

    @Test void everyAttemptIncludingTimeoutsIsChargedBeforeEgress() throws Exception {
        activate("continuous", FIRST, "admin");
        var attempts = new AtomicInteger();
        var flaky = new CheckinMapPilot(config, usage, Clock.fixed(NOW, ZoneOffset.UTC), target -> {
            attempts.incrementAndGet();
            throw new java.net.SocketTimeoutException("simulated upstream timeout");
        });
        var search = browser(SEARCH, "GET", Map.of("keywords", "校园"));
        for (int i = 0; i < 6; i++)
            assertEquals(502, flaky.proxy(search).getStatusCode().value());
        assertEquals(429, flaky.proxy(search).getStatusCode().value());
        assertEquals(6, attempts.get());
    }
}
