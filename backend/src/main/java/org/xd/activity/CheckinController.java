package org.xd.activity;

import jakarta.servlet.http.HttpSession;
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
    public Dashboard enable(@PathVariable long id, @RequestBody Setting setting) {
        return service.enable(id, setting);
    }

    @PostMapping(MANAGE + "/stop")
    public Dashboard stop(@PathVariable long id) {
        return service.stop(id);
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
