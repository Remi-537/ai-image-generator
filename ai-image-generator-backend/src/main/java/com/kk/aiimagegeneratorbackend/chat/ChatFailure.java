package com.kk.aiimagegeneratorbackend.chat;

import org.springframework.http.HttpStatus;

public final class ChatFailure extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ChatFailure(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
