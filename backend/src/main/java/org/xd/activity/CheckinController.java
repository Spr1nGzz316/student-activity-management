package org.xd.activity;

import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.xd.activity.Checkin.*;

@RestController
public class CheckinController {
    private static final String MANAGE = "/api/activities/{id}/checkin";
    private static final String PUBLIC = "/api/public/activities/{code}/checkin";
    private final CheckinService service;

    public CheckinController(CheckinService service) {
        this.service = service;
    }

    @GetMapping(MANAGE)
    public Dashboard dashboard(@PathVariable long id) {
        return service.dashboard(id);
    }

    @PutMapping(MANAGE)
    public Dashboard enable(@PathVariable long id, @RequestBody SettingForm setting) {
        return service.enable(id, setting);
    }

    @PostMapping(MANAGE + "/stop")
    public Dashboard stop(@PathVariable long id, @RequestBody SettingVersion version) {
        return service.stop(id, version);
    }

    private static final String REGISTRATION = MANAGE + "/registrations/{registrationId}";

    @GetMapping(REGISTRATION)
    public AttendanceView attendance(@PathVariable long id, @PathVariable long registrationId, Principal principal) {
        return service.attendanceDetail(id, registrationId, principal == null ? null : principal.getName());
    }

    @PostMapping(path = REGISTRATION + "/operation", consumes = "application/json")
    public AttendanceView operate(@PathVariable long id, @PathVariable long registrationId,
                                  @RequestBody Map<String,Object> body, Principal principal) {
        // 操作人来自登录会话；请求不接受操作人、原因、手机号或自报时间。
        if (!body.keySet().equals(Set.of("action","expectedVersion"))
                || !(body.get("action") instanceof String name)
                || !(body.get("expectedVersion") instanceof Integer || body.get("expectedVersion") instanceof Long)) {
            throw ActivityProblem.invalid("请选择有效的签到操作并刷新记录后重试");
        }
        Operation action;
        try { action = Operation.valueOf(name); }
        catch (IllegalArgumentException ex) { throw ActivityProblem.invalid("未知的签到操作"); }
        return service.operate(id, registrationId,
                new OperationForm(action, ((Number) body.get("expectedVersion")).longValue()),
                principal == null ? null : principal.getName());
    }

    @PostMapping(PUBLIC + "/scan")
    @ResponseStatus(HttpStatus.CREATED)
    public Pass scan(@PathVariable String code, @RequestBody Scan scan, HttpSession session) {
        return service.scan(code, scan, session.getId());
    }

    @PostMapping(PUBLIC)
    @ResponseStatus(HttpStatus.CREATED)
    public Receipt submit(@PathVariable String code, @RequestBody Submission form, HttpSession session) {
        return service.submit(code, form, session.getId());
    }
}
