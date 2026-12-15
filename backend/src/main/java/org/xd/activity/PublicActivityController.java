package org.xd.activity;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.xd.activity.Activity.*;

@RestController
@RequestMapping("/api/public/activities/{code}")
public class PublicActivityController {
    private final ActivityService service;
    private final ActivityFiles files;

    public PublicActivityController(ActivityService service, ActivityFiles files) {
        this.service = service;
        this.files = files;
    }

    @GetMapping
    public Detail view(@PathVariable String code) {
        return service.publicDetail(code);
    }

    @GetMapping("/attachments/{fileId}")
    public ResponseEntity<FileSystemResource> download(@PathVariable String code, @PathVariable long fileId) {
        return files.download(service.publicDetail(code), fileId);
    }

    @PostMapping("/registrations")
    @ResponseStatus(HttpStatus.CREATED)
    public void register(@PathVariable String code, @RequestBody Registration entry) {
        service.register(code, entry);
    }
}
