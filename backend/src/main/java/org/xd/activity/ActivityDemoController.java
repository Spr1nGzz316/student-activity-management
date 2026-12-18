package org.xd.activity;

import java.security.Principal;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/activity-demos")
final class ActivityDemoController {
    private final ActivityDemoService demos;

    ActivityDemoController(ActivityDemoService demos) { this.demos = demos; }

    private static String owner(Principal principal) {
        if (principal == null) throw new ActivityProblem(HttpStatus.UNAUTHORIZED, "请重新登录");
        return principal.getName();
    }

    private static String field(Map<String, Object> input, String name) {
        if (input.size() != 1 || !(input.get(name) instanceof String value) || value.length() > 36)
            throw ActivityProblem.invalid("演示请求格式不正确");
        return value;
    }

    @PostMapping(consumes = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    ActivityDemoService.State create(Principal principal, @RequestBody Map<String,Object> body) {
        return demos.create(owner(principal), field(body, "scenario"));
    }

    @GetMapping("/{id}")
    ActivityDemoService.State current(Principal principal, @PathVariable long id) {
        return demos.current(owner(principal), id);
    }

    @PostMapping(path = "/{id}/{action:race|first-a|first-b|roster|load|apply|end|cleanup}", consumes = "application/json")
    ActivityDemoService.State action(Principal principal, @PathVariable long id, @PathVariable String action,
                                     @RequestBody Map<String,Object> body) {
        return demos.action(owner(principal), id, field(body, "roundId"), action);
    }
}

