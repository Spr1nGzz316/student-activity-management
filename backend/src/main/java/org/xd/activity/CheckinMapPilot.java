package org.xd.activity;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@RestController
public final class CheckinMapPilot {
    private static final String CONFIG = "/__checkin-map/config";
    private static final String PREFIX = "/_AMapService";
    private static final String UPSTREAM = "https://restapi.amap.com";
    private static final Set<String> SEARCH = Set.of("keywords", "city", "citylimit", "children",
            "offset", "page", "extensions", "types", "region", "page_num", "page_size", "show_fields");
    private static final Set<String> CONVERT = Set.of("locations");
    private static final Set<String> SERVER_PARAMETERS = Set.of("key", "jscode", "output", "page", "offset",
            "page_num", "page_size", "extensions", "show_fields", "coordsys");
    private static final Set<String> COMMON = Set.of("output", "platform", "s", "logversion", "sdkversion",
            "plugin", "appname", "csid", "lang", "ts", "_", "callback", "key", "jscode");
    private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9]{16,64}");
    private static final Pattern ADMIN = Pattern.compile("[A-Za-z0-9_.@-]{1,64}");
    private static final Pattern GENERATION = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern CALLBACK = Pattern.compile("[$A-Za-z_][$A-Za-z0-9_]{0,99}");
    private static final int MAX_RESPONSE = 256 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final Path configPath;
    private final Clock clock;
    private final Upstream upstream;
    private final CheckinMapBudget budget;

    @org.springframework.beans.factory.annotation.Autowired
    public CheckinMapPilot(@Value("${app.checkin-map.config-file:/run/activity-map/pilot}") String configPath,
            @Value("${app.checkin-map.usage-dir:/var/lib/activity-map-usage}") String usageDirectory) {
        this(Path.of(configPath), Path.of(usageDirectory), Clock.systemUTC(), new Client());
    }

    CheckinMapPilot(Path configPath, Path usageDirectory, Clock clock, Upstream upstream) {
        this.configPath = configPath;
        this.clock = clock;
        this.upstream = upstream;
        this.budget = new CheckinMapBudget(usageDirectory, clock);
    }

    private record Pilot(String generation, String admin, String key, String code) {
        @Override public String toString() { return "Map pilot credentials [redacted]"; }
    }

    private Pilot active(Instant now) {
        try {
            if (Files.size(configPath) > 256) return null;
            var lines = Files.readAllLines(configPath, StandardCharsets.US_ASCII);
            if (lines.size() != 5 || !GENERATION.matcher(lines.get(1)).matches() || !ADMIN.matcher(lines.get(2)).matches()
                    || !CREDENTIAL.matcher(lines.get(3)).matches() || !CREDENTIAL.matcher(lines.get(4)).matches()
                    || lines.get(3).equals(lines.get(4))) return null;
            String mode = lines.get(0);
            if (!"continuous".equals(mode)) {
                if (!mode.matches("[0-9]{10}")) return null;
                Instant end = Instant.ofEpochSecond(Long.parseLong(mode));
                if (!end.isAfter(now) || end.isAfter(now.plus(Duration.ofHours(4)))) return null;
            }
            return new Pilot(UUID.fromString(lines.get(1)).toString(), lines.get(2), lines.get(3), lines.get(4));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    @RequestMapping(path = CONFIG, method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<?> config(HttpServletRequest request) {
        if (!request.isSecure() || !"same-origin".equals(request.getHeader("Sec-Fetch-Site")))
            return reply(403);
        var principal = request.getUserPrincipal();
        if (principal == null) return reply(401);
        Pilot pilot = active(clock.instant());
        if (pilot == null) return reply(204);
        if (!pilot.admin().equals(principal.getName())) return reply(403);
        if (!budget.available()) return reply(204);
        if ("HEAD".equals(request.getMethod())) return activeResponse(pilot).build();
        var reservation = budget.take(CheckinMapBudget.Kind.CONFIG);
        if (reservation.status() != 200) return rejected(reservation);
        if (!pilot.equals(active(clock.instant()))) return reply(204);
        return activeResponse(pilot).header("Content-Type", "application/json").body(Map.of("webKey", pilot.key()));
    }

    @GetMapping({PREFIX + "/v3/place/text", PREFIX + "/v5/place/text", PREFIX + "/v3/assistant/coordinate/convert"})
    public ResponseEntity<?> proxy(HttpServletRequest request) {
        // Spring also routes HEAD to GET handlers. Only a browser GET can reach the upstream.
        if (!"GET".equals(request.getMethod())) return reply(405);
        if (!request.isSecure() || !"same-origin".equals(request.getHeader("Sec-Fetch-Site")))
            return reply(403);
        var principal = request.getUserPrincipal();
        if (principal == null) return reply(401);
        Pilot pilot = active(clock.instant());
        if (pilot == null) return reply(404);
        if (!pilot.admin().equals(principal.getName())) return reply(403);
        if (!budget.available()) return reply(404);
        String path = request.getRequestURI();
        String raw = request.getQueryString();
        if (raw == null || raw.length() > 4096) return reply(400);
        Set<String> specific = switch (path) {
            case PREFIX + "/v3/place/text", PREFIX + "/v5/place/text" -> SEARCH;
            case PREFIX + "/v3/assistant/coordinate/convert" -> CONVERT;
            default -> null;
        };
        if (specific == null) return reply(404);
        var params = new java.util.TreeMap<>(request.getParameterMap());
        String required = specific == SEARCH ? "keywords" : "locations";
        if (!params.containsKey(required)) return reply(400);
        var query = new ArrayList<String>();
        String callback = null;
        for (var param : params.entrySet()) {
            String name = param.getKey();
            String[] values = param.getValue();
            if (values.length != 1) return reply(400);
            String value = values[0];
            if (value.length() > 240 || value.chars().anyMatch(Character::isISOControl)) return reply(400);
            if (!specific.contains(name) && !COMMON.contains(name)) continue;
            if ("callback".equals(name)) {
                if (!CALLBACK.matcher(value).matches()) return reply(400);
                callback = value;
            } else if (!SERVER_PARAMETERS.contains(name)) {
                query.add(name + "=" + encode(value));
            }
        }
        String input = params.get(required)[0];
        if (specific == SEARCH && (input.isBlank() || input.length() > 80)) return reply(400);
        if (specific == CONVERT && !input.matches("-?[0-9]{1,3}(\\.[0-9]{1,16})?,-?[0-9]{1,2}(\\.[0-9]{1,16})?"))
            return reply(400);
        if (specific == CONVERT) {
            query.add("coordsys=gps");
        } else if (path.startsWith(PREFIX + "/v3/")) {
            query.addAll(java.util.List.of("page=1", "offset=5", "extensions=base"));
        } else {
            query.addAll(java.util.List.of("page_num=1", "page_size=5"));
        }
        query.add("output=json");
        query.add("key=" + pilot.key());
        query.add("jscode=" + pilot.code());
        var reservation = budget.take(specific == SEARCH ? CheckinMapBudget.Kind.SEARCH : CheckinMapBudget.Kind.CONVERT);
        if (reservation.status() != 200) return rejected(reservation);
        if (!pilot.equals(active(clock.instant()))) return reply(404);

        try {
            // Do not forward any incoming headers, follow redirects, or return upstream cookies/scripts.
            String result = upstream.get(URI.create(UPSTREAM + path.substring(PREFIX.length()) + "?" + String.join("&", query)));
            if (result == null || result.contains(pilot.code())) return reply(502);
            var json = JSON.readTree(result);
            if (!json.isObject()) return reply(502);
            String body = JSON.writeValueAsString(json);
            if (body.contains(pilot.code())) return reply(502);
            if (callback != null) body = callback + "(" + body + ");";
            return response(200).header("Content-Type", callback == null ? "application/json; charset=utf-8"
                    : "application/javascript; charset=utf-8").body(body);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return reply(502);
        } catch (IOException | RuntimeException ignored) {
            return reply(502);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static ResponseEntity.BodyBuilder response(int status) {
        return ResponseEntity.status(HttpStatus.valueOf(status)).header("Cache-Control", "no-store")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header("X-Content-Type-Options", "nosniff");
    }

    private static ResponseEntity<?> reply(int status) {
        return response(status).build();
    }

    private static ResponseEntity.BodyBuilder activeResponse(Pilot pilot) {
        return response(200).header("X-Map-Generation", pilot.generation());
    }

    private static ResponseEntity<?> rejected(CheckinMapBudget.Decision decision) {
        var reply = response(decision.status());
        if (decision.retryAfter() > 0) reply.header("Retry-After", Long.toString(decision.retryAfter()));
        return reply.build();
    }

    interface Upstream { String get(URI uri) throws IOException, InterruptedException; }
    private static final class Client implements Upstream {


        @Override
        public String get(URI uri) throws IOException {
            var connection = (javax.net.ssl.HttpsURLConnection) uri.toURL().openConnection(java.net.Proxy.NO_PROXY);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(2800);
            connection.setReadTimeout(2800);
            connection.setRequestProperty("Accept", "application/json");
            try {
                if (connection.getResponseCode() != 200) return null;
                try (var in = connection.getInputStream()) {
                    byte[] bytes = in.readNBytes(MAX_RESPONSE + 1);
                    return bytes.length > MAX_RESPONSE ? null : new String(bytes, StandardCharsets.UTF_8);
                }
            } finally { connection.disconnect(); }
        }
    }

}
