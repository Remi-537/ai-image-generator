package com.kk.aiimagegeneratorbackend.controller;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.kk.aiimagegeneratorbackend.model.Chat.AttachmentView;
import com.kk.aiimagegeneratorbackend.model.Chat.ConversationView;
import com.kk.aiimagegeneratorbackend.model.Chat.MessageView;
import com.kk.aiimagegeneratorbackend.model.Chat.Page;
import com.kk.aiimagegeneratorbackend.model.Chat.ReplyView;
import com.kk.aiimagegeneratorbackend.model.Chat.Retry;
import com.kk.aiimagegeneratorbackend.model.Chat.Send;
import com.kk.aiimagegeneratorbackend.model.Chat.Submitted;
import com.kk.aiimagegeneratorbackend.model.Chat.Title;
import com.kk.aiimagegeneratorbackend.service.ChatService;
import com.kk.aiimagegeneratorbackend.service.EmployeeService;

@RestController
@ConditionalOnWebApplication
@RequestMapping("/api/chat")
public class ChatController {

    private final EmployeeService employees;
    private final ChatService chat;

    public ChatController(EmployeeService employees, ChatService chat) {
        this.employees = employees;
        this.chat = chat;
    }

    @GetMapping("/conversations")
    public Page<ConversationView> conversations(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "30") int limit) {
        return chat.conversations(owner(token), cursor, limit);
    }

    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationView create(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                   @RequestBody(required = false) Title request) {
        return chat.create(owner(token), request == null ? null : request.title());
    }

    @PatchMapping("/conversations/{id}")
    public ConversationView rename(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                   @PathVariable String id, @RequestBody Title request) {
        return chat.rename(owner(token), id, request.title());
    }

    @DeleteMapping("/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                       @PathVariable String id) {
        chat.delete(owner(token), id);
    }

    @GetMapping("/conversations/{id}/messages")
    public Page<MessageView> messages(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                      @PathVariable String id, @RequestParam(required = false) String before,
                                      @RequestParam(defaultValue = "30") int limit) {
        return chat.messages(owner(token), id, before, limit);
    }

    @PostMapping("/conversations/{id}/messages")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Submitted send(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                          @PathVariable String id, @RequestBody Send request) {
        return chat.send(owner(token), id, request);
    }

    @PostMapping("/messages/{id}/replies")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Submitted retry(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                           @PathVariable String id, @RequestBody Retry request) {
        return chat.retry(owner(token), id, request);
    }

    @GetMapping(value = "/replies/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                             @PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no")
                .body(chat.events(owner(token), id, () -> owner(token)));
    }

    @PostMapping("/replies/{id}/stop")
    public ReplyView stop(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                          @PathVariable String id) {
        return chat.stop(owner(token), id);
    }

    @PostMapping("/attachments")
    @ResponseStatus(HttpStatus.CREATED)
    public AttachmentView upload(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                 @RequestParam("file") MultipartFile file) {
        return chat.upload(owner(token), file);
    }

    @GetMapping("/attachments/{id}")
    public AttachmentView attachment(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                     @PathVariable String id) {
        return chat.attachment(owner(token), id);
    }

    @GetMapping("/attachments/{id}/content")
    public ResponseEntity<FileSystemResource> content(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token, @PathVariable String id,
            @RequestParam(defaultValue = "original") String variant) {
        var file = chat.content(owner(token), id, variant);
        var response = ResponseEntity.ok().contentType(MediaType.parseMediaType(file.mediaType()))
                .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff");
        if (file.filename() != null) {
            response.header(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString());
        }
        return response.body(new FileSystemResource(file.path()));
    }

    @PostMapping("/voice/transcriptions")
    public Map<String, String> transcribe(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String token,
                                          @RequestParam("file") MultipartFile file) {
        owner(token);
        return chat.transcribe(file);
    }

    private String owner(String token) {
        return employees.authenticate(token).id();
    }
}
