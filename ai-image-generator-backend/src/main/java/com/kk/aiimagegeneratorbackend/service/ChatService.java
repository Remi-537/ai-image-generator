package com.kk.aiimagegeneratorbackend.service;

import java.io.InputStream;
import java.util.Map;

import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.kk.aiimagegeneratorbackend.model.Chat.AttachmentView;
import com.kk.aiimagegeneratorbackend.model.Chat.Content;
import com.kk.aiimagegeneratorbackend.model.Chat.ConversationView;
import com.kk.aiimagegeneratorbackend.model.Chat.MessageView;
import com.kk.aiimagegeneratorbackend.model.Chat.Page;
import com.kk.aiimagegeneratorbackend.model.Chat.ReplyView;
import com.kk.aiimagegeneratorbackend.model.Chat.Retry;
import com.kk.aiimagegeneratorbackend.model.Chat.Send;
import com.kk.aiimagegeneratorbackend.model.Chat.Submitted;

public interface ChatService {

    Page<ConversationView> conversations(String employeeId, String cursor, int limit);

    ConversationView create(String employeeId, String title);

    ConversationView rename(String employeeId, String id, String title);

    void delete(String employeeId, String id);

    Page<MessageView> messages(String employeeId, String conversationId, String before, int limit);

    Submitted send(String employeeId, String conversationId, Send request);

    Submitted retry(String employeeId, String messageId, Retry request);

    Submitted continueReply(String employeeId, String replyId, String requestId);

    void select(String employeeId, String messageId, String replyId);

    InputStream readAloud(String employeeId, String replyId, String voice);

    SseEmitter events(String employeeId, String replyId, Runnable authorize);

    ReplyView stop(String employeeId, String replyId);

    AttachmentView upload(String employeeId, MultipartFile file);

    AttachmentView attachment(String employeeId, String id);

    Content content(String employeeId, String id, String variant);

    Map<String, String> transcribe(MultipartFile file);
}
