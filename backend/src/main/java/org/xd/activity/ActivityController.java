package org.xd.activity;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.xd.activity.Activity.*;

@RestController
@RequestMapping("/api/activities")
public class ActivityController {
    private final ActivityService service;
    private final ActivityFiles files;

    public ActivityController(ActivityService service, ActivityFiles files) {
        this.service = service;
        this.files = files;
    }

    @GetMapping("/types")
    public List<Type> types() {
        return service.types();
    }

    @GetMapping
    public Page list(Principal user, @RequestParam(defaultValue = "") String keyword,
                     @RequestParam(required = false) Long typeId,
                     @RequestParam(required = false) Status status,
                     @RequestParam(required = false) LocalDate from,
                     @RequestParam(required = false) LocalDate to,
                     @RequestParam(defaultValue = "1") int page) {
        return service.search(new Search(keyword.strip(), typeId, status, from, to, page), user.getName());
    }

    @GetMapping("/{id}")
    public Detail detail(Principal user, @PathVariable long id) {
        return service.managedDetail(id, user.getName());
    }

    @GetMapping("/{id}/registrations")
    public Roster registrations(Principal user, @PathVariable long id, @RequestParam(defaultValue = "1") int page,
                                @RequestParam(required = false) Boolean checkedIn) {
        return service.managedRoster(id, user.getName(), "", page, checkedIn);
    }

    // 关键词可能是完整手机号，放在请求体中，避免写到 URL 和访问日志。
    @PostMapping("/{id}/registrations/search")
    public Roster searchRegistrations(Principal user, @PathVariable long id, @RequestBody RosterQuery query) {
        return service.managedRoster(id, user.getName(), query.keyword(), query.page() == null ? 1 : query.page(), query.checkedIn());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Detail create(Principal user, @RequestBody Form form) {
        return service.create(user.getName(), form, List.of());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Detail createWithFiles(Principal user, @RequestPart Form activity,
                                  @RequestPart List<MultipartFile> attachments) {
        return service.create(user.getName(), activity, attachments);
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Detail edit(@PathVariable long id, @RequestBody Form form) {
        return service.edit(id, form, List.of());
    }

    @PutMapping(value = "/{id}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Detail editWithFiles(@PathVariable long id, @RequestPart Form activity,
                                @RequestPart List<MultipartFile> attachments) {
        return service.edit(id, activity, attachments);
    }

    @PostMapping("/{id}/publish")
    public Detail publish(@PathVariable long id, @RequestBody Publication options) {
        return service.publish(id, options);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, @RequestBody VersionRequest version) {
        service.delete(id, version.version());
    }

    @GetMapping("/{id}/attachments/{fileId}")
    public ResponseEntity<FileSystemResource> download(Principal user, @PathVariable long id, @PathVariable long fileId) {
        return files.download(service.managedDetail(id, user.getName()), fileId);
    }
}
