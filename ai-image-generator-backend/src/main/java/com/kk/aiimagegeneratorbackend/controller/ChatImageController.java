package com.kk.aiimagegeneratorbackend.controller;

import java.io.IOException;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.kk.aiimagegeneratorbackend.model.ChatImage.Context;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Mode;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Request;
import com.kk.aiimagegeneratorbackend.model.ChatImage.View;
import com.kk.aiimagegeneratorbackend.service.ChatImageService;
import com.kk.aiimagegeneratorbackend.service.EmployeeService;

@RestController
@ConditionalOnWebApplication
@RequestMapping("/api/chat")
public class ChatImageController {

    private final EmployeeService employees;
    private final ChatImageService images;

    public ChatImageController(EmployeeService employees, ChatImageService images) {
        this.employees = employees;
        this.images = images;
    }

    @GetMapping("/conversations/{id}/image-context")
    public Context context(@PathVariable String id) {
        return images.context(employees.authenticate().id(), id);
    }

    @PutMapping("/conversations/{id}/image-mode")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void mode(@PathVariable String id, @RequestBody Mode request) {
        images.saveMode(employees.authenticate().id(), id, request.mode());
    }

    @PostMapping("/conversations/{id}/images")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public View send(@PathVariable String id, @RequestBody Request request) {
        return images.send(employees.authenticate().id(), id, request);
    }

    @GetMapping("/images/{id}")
    public View detail(@PathVariable String id) {
        return images.detail(employees.authenticate().id(), id);
    }

    @GetMapping("/images/{id}/{variant}")
    public ResponseEntity<FileSystemResource> result(@PathVariable String id, @PathVariable String variant) throws IOException {
        var image = images.result(employees.authenticate().id(), id, variant);
        String filename = "original".equals(variant) ? "chat-image-" + id + "." + image.extension() : null;
        return ImageJobController.image(image, filename);
    }
}
