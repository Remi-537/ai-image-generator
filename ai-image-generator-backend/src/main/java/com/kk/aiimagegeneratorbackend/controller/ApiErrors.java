package com.kk.aiimagegeneratorbackend.controller;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.server.ResponseStatusException;

import com.kk.aiimagegeneratorbackend.chat.ChatFailure;

@Slf4j
@RestControllerAdvice
public class ApiErrors {

    @ExceptionHandler(ChatFailure.class)
    public ResponseEntity<Map<String, String>> chat(ChatFailure exception) {
        return ResponseEntity.status(exception.status()).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("message", exception.getMessage(), "code", exception.code()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> status(ResponseStatusException exception) {
        return ResponseEntity.status(exception.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("message", exception.getReason()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> size(HttpServletRequest request) {
        if (request.getRequestURI().startsWith(request.getContextPath() + "/api/chat/")) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("message", "文件大小超过上传限制", "code", "FILE_TOO_LARGE"));
        }
        return imageUploadTooLarge();
    }

    static ResponseEntity<Map<String, String>> imageUploadTooLarge() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("message", "单张照片不能超过 12 MB"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest().body(Map.of("message", "提交内容格式不正确"));
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void closedStream() {
        // 客户端已经断开，容器无法再写入错误响应。
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> io(IOException exception) {
        log.warn("处理图片文件失败，异常类型 {}", exception.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(Map.of("message", "处理图片文件失败，请稍后重试"));
    }
}
