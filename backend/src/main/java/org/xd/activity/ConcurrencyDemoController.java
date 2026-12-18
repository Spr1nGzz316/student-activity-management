package org.xd.activity;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.Principal;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** 沿用 SecurityConfig 的管理员认证、密码变更失效检查与 Spring CSRF。 */
@RestController
@RequestMapping("/api/concurrency-demo")
public final class ConcurrencyDemoController {
    private final ConcurrentHashMap<String, DemoRound> rounds = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DemoEditRound> editRounds = new ConcurrentHashMap<>();
    private final DemoApi api;
    private final Path stateDir;
    private final boolean isolated;
    private final String jdbcUrl;
    private final JdbcTemplate jdbc;

    public ConcurrencyDemoController(
            @Value("${app.concurrency-demo.api-url:}") String url,
            @Value("${app.concurrency-demo.password-file:}") String passwordFile,
            @Value("${app.concurrency-demo.state-dir:}") String directory,
            @Value("${app.concurrency-demo.isolated:false}") boolean isolated,
            @Value("${spring.datasource.url:}") String jdbcUrl, JdbcTemplate jdbc) {
        this.isolated = isolated;
        this.jdbcUrl = jdbcUrl;
        this.jdbc = jdbc;
        this.stateDir = directory.isBlank() ? null : Path.of(directory);
        this.api = !isolated && DemoApi.allowed(url) && !passwordFile.isBlank()
                ? new DemoApi(url, Path.of(passwordFile)) : null;
    }

    // 仅独立实例能给出肯定答复。正式实例即使误配成目标，也不会通过此检查。
    @GetMapping("/isolated-check")
    public Map<String, Boolean> isolatedCheck() {
        if (!isolated || !jdbcUrl.matches("jdbc:mysql://(?:race-demo-db:3306|(?:127\\.0\\.0\\.1|localhost):[0-9]{4,5})/activity_race_demo(?:\\?.*)?")
                || !"activity_race_demo".equals(jdbc.queryForObject("SELECT DATABASE()", String.class)))
            throw new ActivityProblem(HttpStatus.NOT_FOUND, "未启用独立演示实例");
        return Map.of("isolated", true);
    }

    private DemoRound round(Principal principal) {
        if (principal == null || principal.getName().isBlank())
            throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请重新登录");
        if (api == null) throw new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "未配置独立演示实例");
        String owner = principal.getName().strip().toLowerCase(Locale.ROOT);
        return rounds.computeIfAbsent(owner, name -> {
            if (stateDir != null && (!stateDir.isAbsolute() || !Files.isDirectory(stateDir, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isWritable(stateDir)))
                throw new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "演示快照存储不可用");
            String filename = UUID.nameUUIDFromBytes(name.getBytes(UTF_8)) + ".json";
            return new DemoRound(api, stateDir == null ? null : stateDir.resolve(filename));
        });
    }

    private DemoEditRound editRound(Principal principal) {
        // Reuse existing auth, target and storage checks, with a separate checkpoint per mode.
        if (principal == null || principal.getName().isBlank())
            throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请重新登录");
        if (api == null) throw new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "未配置独立演示实例");
        String owner = principal.getName().strip().toLowerCase(Locale.ROOT);
        return editRounds.computeIfAbsent(owner, name -> {
            if (stateDir != null && (!stateDir.isAbsolute() || !Files.isDirectory(stateDir, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isWritable(stateDir)))
                throw new ActivityProblem(HttpStatus.SERVICE_UNAVAILABLE, "演示快照存储不可用");
            String filename = UUID.nameUUIDFromBytes(name.getBytes(UTF_8)) + "-edit.json";
            return new DemoEditRound(api, stateDir == null ? null : stateDir.resolve(filename));
        });
    }

    @GetMapping("/edit")
    public DemoEditRound.State currentEdit(Principal principal) { return editRound(principal).state(); }

    @PostMapping(path = "/edit/{action:prepare|race|first-a|first-b|load|apply|end}", consumes = "application/json")
    public DemoEditRound.State edit(Principal principal, @PathVariable String action,
                                   @RequestBody Map<String, Object> input) {
        return editRound(principal).run(action, roundId(input));
    }

    private static String roundId(Map<String, Object> input) {
        // 不能传目标网址、活动 ID 或自定义报名/编辑资料。
        if (input.size() != 1 || !(input.get("roundId") instanceof String id) || id.length() > 36)
            throw ActivityProblem.invalid("请仅提交当前演示轮次");
        return id;
    }

    @GetMapping
    public DemoRound.State current(Principal principal) {
        return round(principal).state();
    }

    @GetMapping("/roster")
    public DemoRound.State roster(Principal principal, @RequestParam String roundId) {
        return round(principal).run("roster", roundId);
    }

    @PostMapping(path = "/{action:prepare|race|end}", consumes = "application/json")
    public DemoRound.State command(Principal principal, @PathVariable String action,
                                   @RequestBody Map<String, Object> input) {
        return round(principal).run(action, roundId(input));
    }
}
