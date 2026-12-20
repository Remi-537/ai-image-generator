package com.kk.aiimagegeneratorbackend.controller;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.kk.aiimagegeneratorbackend.image.ImageFiles.ImageFile;
import com.kk.aiimagegeneratorbackend.model.ImageJob.Request;
import com.kk.aiimagegeneratorbackend.model.ImageJob.View;
import com.kk.aiimagegeneratorbackend.service.EmployeeService;
import com.kk.aiimagegeneratorbackend.service.ImageJobService;

@RestController
@ConditionalOnWebApplication
@RequestMapping("/api")
public class ImageJobController {

    private final EmployeeService employees;
    private final ImageJobService jobs;

    public ImageJobController(EmployeeService employees, ImageJobService jobs) {
        this.employees = employees;
        this.jobs = jobs;
    }

    @PostMapping("/assets")
    public ResponseEntity<Map<String, String>> upload(
            @RequestParam("file") MultipartFile file) throws IOException {
        if (file.getSize() > 12L * 1024 * 1024) return ApiErrors.imageUploadTooLarge();
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", jobs.upload(owner(), file.getBytes())));
    }

    @GetMapping("/assets/{id}")
    public ResponseEntity<FileSystemResource> asset(@PathVariable String id) throws IOException {
        return image(jobs.asset(owner(), id), null);
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public View create(@RequestBody Request request) {
        return jobs.create(owner(), request);
    }

    @GetMapping("/jobs")
    public List<View> history(@RequestParam(required = false) String before) {
        return jobs.history(owner(), before);
    }

    @GetMapping("/jobs/{id}")
    public View detail(@PathVariable String id) {
        return jobs.detail(owner(), id);
    }

    @GetMapping("/jobs/{id}/images/{variant}")
    public ResponseEntity<FileSystemResource> result(
            @PathVariable String id,
            @PathVariable String variant) throws IOException {
        ImageFile file = jobs.result(owner(), id, variant);
        return image(file, variant.equals("original") ? "curtain-" + id + "." + file.extension() : null);
    }

    private String owner() {
        return employees.authenticate().id();
    }

    private ResponseEntity<FileSystemResource> image(ImageFile image, String filename) throws IOException {
        FileSystemResource resource = new FileSystemResource(image.path());
        var response = ResponseEntity.ok().contentType(image.type()).contentLength(resource.contentLength())
                .varyBy(HttpHeaders.COOKIE)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate().immutable());
        if (filename != null) {
            response.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString());
        }
        return response.body(resource);
    }
}
