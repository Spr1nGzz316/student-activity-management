package org.xd.activity;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.xd.activity.DemoRound.*;

/**
 * 内网演示实例的客户端。不接收浏览器提供的地址、凭据、Cookie 或活动 ID。
 * HTTP/1.1 连接池共用，Cookie 和 CSRF 则由每位参与者单独持有。
 */
final class DemoApi {
    static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).proxy(ProxySelector.of(null))
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(2)).build();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Set<String> REASONS = Set.of("报名人数已满", "报名已截止", "该手机号已报名本场活动",
            "活动宣传页已失效", "活动不存在或已删除");
    private final String base;
    private final Path secret;

    DemoApi(String base, Path secret) {
        this.base = base;
        this.secret = secret;
    }

    static boolean allowed(String url) {
        if ("http://race-demo-api:8085".equals(url)) return true;
        if (url == null || !url.matches("http://127\\.0\\.0\\.1:[1-9][0-9]{3,4}")) return false;
        int port = URI.create(url).getPort();
        return port >= 1024 && port <= 65535 && port != 8085;
    }

    static final class Failure extends RuntimeException {
        Failure(String message) { super(message); }
    }

    private String password() {
        try {
            if (!allowed(base) || !secret.isAbsolute() || Files.size(secret) > 128)
                throw new Failure("演示实例配置不可用");
            String password = Files.readString(secret, UTF_8).stripTrailing();
            if (password.length() < 12 || password.getBytes(UTF_8).length > 72 || password.isBlank())
                throw new Failure("演示实例配置不可用");
            return password;
        } catch (IOException e) {
            throw new Failure("无法读取独立演示实例的配置");
        }
    }

    Session admin() {
        String password = password();
        Session session = new Session();
        try {
            session.csrf();
            String body = "username=admin&password=" + URLEncoder.encode(password, UTF_8);
            session.send(session.request("/api/auth/login")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), "演示实例登录", 204);
            session.csrf();
            // 即使登录成功，也不能只凭相同的账号名判断数据源已隔离。
            JsonNode marker = session.get("/api/concurrency-demo/isolated-check", "核实独立演示实例");
            if (!marker.path("isolated").isBoolean() || !marker.path("isolated").asBoolean(false))
                throw new Failure("未能确认独立演示数据源，已停止操作");
            return session;
        } catch (RuntimeException e) {
            session.close();
            throw e;
        }
    }

    void seed(String code, Activity.Registration data) {
        try (Session seed = new Session()) {
            seed.csrf();
            var reply = seed.send(seed.signup(code, data), "样例报名", 201);
            if (reply.body().length != 0) throw new Failure("样例报名返回了非预期的响应体");
        }
    }

    record Result(String at, Racer racer) {}

    List<Result> race(String code, List<Activity.Registration> people, Runnable onStart) {
        try (Session left = new Session(); Session right = new Session()) {
            left.csrf();
            right.csrf();
            if (left.sessionId().equals(right.sessionId()) || left.token.equals(right.token))
                throw new Failure("未能取得两个独立的报名会话");
            HttpRequest a = left.signup(code, people.get(1)), b = right.signup(code, people.get(2));
            onStart.run();
            // 不在两个提交之间等待任何响应；两个请求各自记录完成时间。
            var first = submit(a, A);
            var second = submit(b, B);
            return List.of(first.join(), second.join());
        }
    }

    private static CompletableFuture<Result> submit(HttpRequest request, String name) {
        long start = System.nanoTime();
        try {
            return CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
                    .handle((response, error) -> completed(start, name, response, error));
        } catch (RuntimeException error) {
            return CompletableFuture.completedFuture(completed(start, name, null, error));
        }
    }

    private static Result completed(long start, String name, HttpResponse<byte[]> response, Throwable error) {
        double ms = Math.round((System.nanoTime() - start) / 1000.0) / 1000.0;
        String at = Instant.now().toString();
        if (error instanceof CompletionException) error = error.getCause();
        if (error != null) {
            String status = error instanceof HttpTimeoutException ? "请求超时" : "请求失败";
            return new Result(at, new Racer(name, status, null, ms, false, false, "未收到可确认的响应"));
        }
        return new Result(at, feedback(name, response.statusCode(), ms, response.body()));
    }

    static Racer feedback(String name, int code, double ms, byte[] body) {
        boolean empty = body.length == 0;
        String reason = empty ? "空响应体" : "返回了非预期响应";
        if (!empty) {
            try {
                String message = JSON.readTree(body).path("message").asString("");
                if (REASONS.contains(message)) reason = message;
            } catch (RuntimeException ignored) {
                // 不把上游错误页、日志、异常栈等透给投屏页。
            }
        }
        boolean full = code == 409 && "报名人数已满".equals(reason);
        String status = code == 201 && empty ? "报名成功" : full ? "名额已满" : "结果异常";
        return new Racer(name, status, code, ms, empty, full, reason);
    }

    record EditResult(String name, Integer status, double ms, boolean conflict, long version, String message) {}

    static CompletableFuture<EditResult> submitEdit(HttpRequest request, String name) {
        long start = System.nanoTime();
        return CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).handle((reply, error) -> {
            double ms = Math.round((System.nanoTime() - start) / 1000.0) / 1000.0;
            if (error instanceof CompletionException) error = error.getCause();
            if (error != null) return new EditResult(name, null, ms, false, 0,
                    error instanceof HttpTimeoutException ? "请求超时，未确认结果" : "请求失败，未确认结果");
            try {
                JsonNode data = JSON.readTree(reply.body());
                boolean conflict = reply.statusCode() == 409
                        && "ACTIVITY_VERSION_CONFLICT".equals(data.path("code").asString(""));
                long version = reply.statusCode() == 200 ? data.path("activity").path("version").asLong(0) : 0;
                return new EditResult(name, reply.statusCode(), ms, conflict, version,
                        conflict ? "活动已被另一会话修改（版本冲突）" : reply.statusCode() == 200 && version > 0
                                ? "保存成功" : "未收到预期业务响应");
            } catch (RuntimeException e) {
                return new EditResult(name, reply.statusCode(), ms, false, 0, "未收到预期业务响应");
            }
        });
    }

    final class Session implements AutoCloseable {
        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
        private String token;

        private HttpRequest.Builder request(String path) {
            URI uri = URI.create(base + path);
            var builder = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json");
            try {
                cookies.get(uri, Map.of()).forEach((name, values) -> {
                    if (!values.isEmpty()) builder.header(name, String.join("; ", values));
                });
            } catch (IOException e) {
                throw new Failure("独立会话不可用");
            }
            if (token != null) builder.header("X-CSRF-TOKEN", token);
            return builder;
        }

        private HttpResponse<byte[]> send(HttpRequest request, String operation, int... expected) {
            try {
                var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
                cookies.put(request.uri(), response.headers().map());
                for (int status : expected) if (response.statusCode() == status) return response;
                throw new Failure(operation + "：HTTP " + response.statusCode());
            } catch (HttpTimeoutException timeout) {
                throw new Failure(operation + "超时，未确认结果");
            } catch (IOException e) {
                throw new Failure(operation + "失败，无法连接演示实例");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Failure(operation + "中断，未确认结果");
            }
        }

        String sessionId() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> "ACTIVITY_SESSION".equals(c.getName()) && !c.getValue().isBlank())
                    .map(HttpCookie::getValue).findFirst().orElseThrow(() -> new Failure("独立会话不可用"));
        }

        private void csrf() {
            token = get("/api/auth/csrf", "取得请求校验令牌").path("token").asString("");
            if (token.isBlank()) throw new Failure("未取得有效的请求校验令牌");
            sessionId();
        }

        HttpRequest edit(String path, Object data) { return jsonRequest(path, "PUT", data); }

        private HttpRequest postRequest(String path, Object data) { return jsonRequest(path, "POST", data); }

        private HttpRequest jsonRequest(String path, String method, Object data) {
            return request(path).header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(data))).build();
        }

        private HttpRequest signup(String code, Activity.Registration data) {
            if (!code.matches("[a-f0-9]{32}")) throw new Failure("本轮报名入口无效");
            return postRequest("/api/public/activities/" + code + "/registrations", data);
        }

        JsonNode get(String path, String operation) {
            return JSON.readTree(send(request(path).GET().build(), operation, 200).body());
        }

        JsonNode create(String path, Object data, String operation, int status) {
            return JSON.readTree(send(postRequest(path, data), operation, status).body()).path("activity");
        }

        JsonNode findForEnd(String path) {
            var response = send(request(path).GET().build(), "核对待清理活动", 200, 404);
            return response.statusCode() == 404 ? null : JSON.readTree(response.body()).path("activity");
        }

        void delete(String path, long version) {
            send(jsonRequest(path,"DELETE", Map.of("version", version)), "结束本轮活动", 204);
            send(request(path).GET().build(), "复核活动已移除", 404);
        }

        @Override public void close() {
            if (token == null || token.isBlank()) return;
            try {
                send(request("/api/auth/logout").POST(HttpRequest.BodyPublishers.noBody()).build(), "关闭会话", 204);
            } catch (RuntimeException ignored) {
                // 不重试写操作。未主动注销的独立会话由服务端按超时回收。
            }
        }
    }
}
