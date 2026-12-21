package com.kk.aiimagegeneratorbackend.service.impl;

import java.io.InputStream;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.json.JsonMapper;

import com.kk.aiimagegeneratorbackend.chat.ChatEvents;
import com.kk.aiimagegeneratorbackend.chat.ChatFailure;
import com.kk.aiimagegeneratorbackend.chat.ChatFiles;
import com.kk.aiimagegeneratorbackend.chat.ChatReplyWorker;
import com.kk.aiimagegeneratorbackend.chat.ChatTimeline;
import com.kk.aiimagegeneratorbackend.chat.DeepSeekChatClient;
import com.kk.aiimagegeneratorbackend.mapper.ChatMapper;
import com.kk.aiimagegeneratorbackend.model.Chat.Attachment;
import com.kk.aiimagegeneratorbackend.model.Chat.AttachmentView;
import com.kk.aiimagegeneratorbackend.model.Chat.Content;
import com.kk.aiimagegeneratorbackend.model.Chat.Conversation;
import com.kk.aiimagegeneratorbackend.model.Chat.ConversationView;
import com.kk.aiimagegeneratorbackend.model.Chat.Message;
import com.kk.aiimagegeneratorbackend.model.Chat.MessageView;
import com.kk.aiimagegeneratorbackend.model.Chat.Page;
import com.kk.aiimagegeneratorbackend.model.Chat.Reply;
import com.kk.aiimagegeneratorbackend.model.Chat.ReplyView;
import com.kk.aiimagegeneratorbackend.model.Chat.Retry;
import com.kk.aiimagegeneratorbackend.model.Chat.Send;
import com.kk.aiimagegeneratorbackend.model.Chat.Status;
import com.kk.aiimagegeneratorbackend.model.Chat.Submitted;
import com.kk.aiimagegeneratorbackend.service.ChatImageService;
import com.kk.aiimagegeneratorbackend.service.ChatService;

@Slf4j
@Service
@ConditionalOnWebApplication
public class ChatServiceImpl implements ChatService {

    private static final String DEFAULT_TITLE = "新对话";
    private static final long DRAFT_LIFETIME = Duration.ofHours(24).toMillis();

    private final ChatMapper mapper;
    private final ChatFiles files;
    private final DeepSeekChatClient provider;
    private final ChatReplyWorker worker;
    private final ChatEvents stream;
    private final ChatImageService images;
    private final ChatTimeline timeline;
    private final JsonMapper json;
    private final TransactionTemplate transactions;

    public ChatServiceImpl(ChatMapper mapper, ChatFiles files, DeepSeekChatClient provider,
                           ChatReplyWorker worker, ChatEvents stream, ChatImageService images, ChatTimeline timeline,
                           JsonMapper json, PlatformTransactionManager transactionManager) {
        this.mapper = mapper;
        this.files = files;
        this.provider = provider;
        this.worker = worker;
        this.stream = stream;
        this.images = images;
        this.timeline = timeline;
        this.json = json;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    public Page<ConversationView> conversations(String employeeId, String cursor, int limit) {
        checkLimit(limit);
        Long beforeAt = null;
        String beforeId = null;
        if (cursor != null) {
            int split = cursor.indexOf(':');
            if (split < 1) throw bad("会话游标无效");
            beforeAt = positive(cursor.substring(0, split));
            beforeId = cursor.substring(split + 1);
            if (!beforeId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw bad("会话游标无效");
        }
        var rows = mapper.conversations(employeeId, beforeAt, beforeId, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            Conversation last = rows.get(limit - 1);
            next = last.updatedAt() + ":" + last.id();
        }
        return new Page<>(rows.stream().limit(limit).map(this::view).toList(), next);
    }

    @Override
    public ConversationView create(String employeeId, String title) {
        long now = System.currentTimeMillis();
        Conversation row = new Conversation(id(), employeeId, title(title, true), now, now, null);
        mapper.insertConversation(row);
        return view(row);
    }

    @Override
    public ConversationView rename(String employeeId, String id, String title) {
        return transactions.execute(status -> {
            lock(employeeId);
            Conversation existing = conversation(employeeId, id);
            if (mapper.rename(employeeId, id, title(title, false), timestamp(existing)) == 0) throw missing();
            return view(conversation(employeeId, id));
        });
    }

    @Override
    public void delete(String employeeId, String id) {
        List<Attachment> removed = transactions.execute(status -> {
            lock(employeeId);
            conversation(employeeId, id);
            List<Attachment> assets = mapper.conversationAttachments(employeeId, id);
            if (mapper.deleteConversation(employeeId, id) == 0) throw missing();
            return assets.stream().filter(file -> mapper.deleteUnusedAttachment(employeeId, file.id()) == 1).toList();
        });
        worker.cancelConversation(id);
        removed.forEach(this::remove);
    }

    @Override
    public Page<MessageView> messages(String employeeId, String conversationId, String before, int limit) {
        checkLimit(limit);
        Long sequence = before == null ? null : positive(before);
        return transactions.execute(status -> {
            conversation(employeeId, conversationId);
            ChatTimeline.Tree tree = timeline.load(employeeId, conversationId);
            List<Message> rows = tree.path(tree.active()).stream()
                    .filter(row -> sequence == null || row.sequence() < sequence).limit(limit + 1L).toList();
            String next = rows.size() > limit ? Long.toString(rows.get(limit - 1).sequence()) : null;
            return new Page<>(rows.stream().limit(limit).map(row -> view(row, tree)).toList(), next);
        });
    }

    @Override
    public Submitted send(String employeeId, String conversationId, Send request) {
        if (request == null) throw bad("请提交消息");
        String requestId = requestId(request.clientRequestId());
        String text = request.text() == null ? "" : request.text().strip();
        boolean thinking = Boolean.TRUE.equals(request.thinking());
        boolean search = Boolean.TRUE.equals(request.search());
        List<String> attachmentIds = request.attachmentIds() == null ? List.of() : request.attachmentIds();
        if (text.length() > 32_000) throw bad("消息不能超过 32000 字符");
        if (attachmentIds.size() > 8 || new HashSet<>(attachmentIds).size() != attachmentIds.size()
                || attachmentIds.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw bad("每条消息最多可添加 8 个不同的附件");
        }
        return transactions.execute(status -> {
            lock(employeeId);
            Conversation chat = conversation(employeeId, conversationId);
            ChatTimeline.Tree tree = timeline.load(employeeId, conversationId);
            Message edited = tree.find(request.editMessageId());
            if (request.editMessageId() != null && (edited == null || edited.activeReplyId() == null)) throw missing();
            List<String> references = edited == null ? attachmentIds
                    : mapper.attachments(employeeId, edited.id()).stream().map(Attachment::id).toList();
            if (text.isEmpty() && references.isEmpty()) throw bad("请输入消息或添加附件");
            Reply existing = mapper.submitted(employeeId, requestId);
            if (existing != null) {
                Message original = mapper.message(employeeId, existing.messageId());
                if (existing.version() != 1 || !conversationId.equals(existing.conversationId())
                        || !text.equals(original.text()) || existing.thinking() != thinking
                        || existing.search() != search || !references.equals(mapper.attachments(employeeId,
                        existing.messageId()).stream().map(Attachment::id).toList())
                        || !Objects.equals(request.editMessageId(), tree.links().get(original.id()).editSourceId())) {
                    throw requestConflict();
                }
                return submitted(existing);
            }
            provider.requireAvailable();
            checkIdle(chat.id());
            for (String file : references) attachmentRow(employeeId, file);
            long now = timestamp(chat);
            long sequence = mapper.lastSequence(chat.id()) + 1;
            Reply reply = pending(id(), chat.id(), employeeId, 1, requestId, thinking, search, now);
            Message message = new Message(reply.messageId(), chat.id(), employeeId, sequence, text, reply.id(), now);
            mapper.insertMessage(message);
            timeline.append(tree, message, request.editMessageId());
            for (int index = 0; index < references.size(); index++) {
                mapper.linkAttachment(reply.messageId(), references.get(index), index);
            }
            mapper.insertReply(reply);
            if (sequence == 1 && DEFAULT_TITLE.equals(chat.title()) && !text.isBlank()) {
                String compact = text.replaceAll("\\s+", " ");
                int end = compact.offsetByCodePoints(0, Math.min(28, compact.codePointCount(0, compact.length())));
                mapper.rename(employeeId, chat.id(), compact.substring(0, end), now);
            } else {
                mapper.touch(employeeId, chat.id(), now);
            }
            return submitted(reply);
        });
    }

    @Override
    public Submitted retry(String employeeId, String messageId, Retry request) {
        if (request == null) throw bad("请提交重新生成请求");
        String requestId = requestId(request.clientRequestId());
        return transactions.execute(status -> {
            lock(employeeId);
            Message message = mapper.message(employeeId, messageId);
            if (message == null) throw missing();
            Reply existing = mapper.submitted(employeeId, requestId);
            if (existing != null) {
                if (existing.version() <= 1 || !messageId.equals(existing.messageId())
                        || !continuationSource(existing).isEmpty()
                        || request.thinking() != null && request.thinking() != existing.thinking()
                        || request.search() != null && request.search() != existing.search()) {
                    throw requestConflict();
                }
                return submitted(existing);
            }
            provider.requireAvailable();
            Conversation context = conversation(employeeId, message.conversationId());
            checkIdle(context.id());
            ChatTimeline.Tree tree = timeline.load(employeeId, context.id());
            Reply previous = reply(employeeId, message.activeReplyId());
            long now = timestamp(context);
            Reply retry = pending(messageId, context.id(), employeeId, mapper.lastVersion(messageId) + 1,
                    requestId, Objects.requireNonNullElse(request.thinking(), previous.thinking()),
                    Objects.requireNonNullElse(request.search(), previous.search()), now);
            mapper.insertReply(retry);
            mapper.selectReply(employeeId, messageId, retry.id());
            timeline.choose(tree, message, retry.id());
            mapper.touch(employeeId, context.id(), now);
            return submitted(retry);
        });
    }

    @Override
    public void select(String employeeId, String messageId, String replyId) {
        transactions.executeWithoutResult(status -> {
            lock(employeeId);
            Message message = mapper.message(employeeId, messageId);
            if (message == null || message.activeReplyId() == null) throw missing();
            checkIdle(message.conversationId());
            ChatTimeline.Tree tree = timeline.load(employeeId, message.conversationId());
            if (replyId != null) {
                Reply version = reply(employeeId, replyId);
                if (!messageId.equals(version.messageId())) throw missing();
                mapper.selectReply(employeeId, messageId, replyId);
            }
            timeline.choose(tree, message, replyId == null ? message.activeReplyId() : replyId);
        });
    }

    @Override
    public Submitted continueReply(String employeeId, String replyId, String requestId) {
        String clientRequestId = requestId(requestId);
        return transactions.execute(status -> {
            lock(employeeId);
            Reply previous = reply(employeeId, replyId);
            Reply existing = mapper.submitted(employeeId, clientRequestId);
            if (existing != null) {
                if (!previous.id().equals(continuationSource(existing))) throw requestConflict();
                return submitted(existing);
            }
            Conversation chat = conversation(employeeId, previous.conversationId());
            checkIdle(chat.id());
            ChatTimeline.Tree tree = timeline.load(employeeId, chat.id());
            Message message = tree.find(previous.messageId());
            if (message == null || !message.id().equals(tree.active()) || !replyId.equals(message.activeReplyId())
                    || !stream.canContinue(previous)) throw bad("该回复目前无法续写");
            provider.requireAvailable();
            long now = timestamp(chat);
            Reply next = pending(message.id(), chat.id(), employeeId, mapper.lastVersion(message.id()) + 1,
                    clientRequestId, previous.thinking(), false, now);
            mapper.insertReply(next);
            mapper.seedReply(next.id(), previous.answer(),
                    json.writeValueAsString(Map.of("continued_from", previous.id())));
            mapper.selectReply(employeeId, message.id(), next.id());
            mapper.touch(employeeId, chat.id(), now);
            return submitted(next);
        });
    }

    private String continuationSource(Reply row) {
        return row.providerBlocks() == null ? "" : json.readTree(row.providerBlocks()).path("continued_from").asText("");
    }

    @Override
    public InputStream readAloud(String employeeId, String replyId, String voice) {
        Reply row = reply(employeeId, replyId);
        if (row.answer().isBlank() || row.status().active()) throw bad("没有可朗读的回答");
        return provider.readAloud(row.answer(), voice);
    }

    @Override
    public SseEmitter events(String employeeId, String replyId, Runnable authorize) {
        return stream.subscribe(reply(employeeId, replyId), authorize);
    }

    @Override
    public ReplyView stop(String employeeId, String replyId) {
        reply(employeeId, replyId);
        if (mapper.stop(employeeId, replyId, System.currentTimeMillis()) == 1) worker.cancel(replyId);
        return stream.view(reply(employeeId, replyId));
    }

    @Override
    public AttachmentView upload(String employeeId, MultipartFile file) {
        provider.requireAvailable();
        var local = files.save(employeeId, file);
        DeepSeekChatClient.Uploaded uploaded = null;
        try {
            uploaded = provider.upload(local.path(), local.name(), local.mediaType(), local.purpose());
            var row = new Attachment(local.id(), employeeId, local.name(), local.mediaType(), local.size(),
                    local.thumbnail(), uploaded.id(), uploaded.expiresAt(), System.currentTimeMillis());
            mapper.insertAttachment(row);
            return view(row);
        } catch (RuntimeException exception) {
            files.remove(employeeId, local.id());
            if (uploaded != null) provider.deleteFile(uploaded.id());
            throw exception;
        }
    }

    @Override
    public AttachmentView attachment(String employeeId, String id) {
        return view(attachmentRow(employeeId, id));
    }

    @Override
    public Content content(String employeeId, String id, String variant) {
        return files.content(attachmentRow(employeeId, id), variant);
    }

    @Override
    public Map<String, String> transcribe(MultipartFile file) {
        provider.requireAvailable();
        return Map.of("text", files.transcribe(file, provider));
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    void cleanDrafts() {
        for (Attachment attachment : mapper.expiredAttachments(System.currentTimeMillis() - DRAFT_LIFETIME)) {
            Boolean removed = transactions.execute(status -> {
                mapper.lockEmployee(attachment.employeeId());
                return mapper.deleteUnusedAttachment(attachment.employeeId(), attachment.id()) == 1;
            });
            if (Boolean.TRUE.equals(removed)) remove(attachment);
        }
    }

    private void remove(Attachment attachment) {
        files.remove(attachment.employeeId(), attachment.id());
        provider.deleteFile(attachment.providerFileId());
        log.info("已清理对话附件 {}", attachment.id());
    }

    private MessageView view(Message row, ChatTimeline.Tree tree) {
        String employeeId = row.employeeId();
        if (row.activeReplyId() == null) {
            var versions = images.versions(employeeId, row.id());
            var active = versions.isEmpty() ? null : versions.get(0);
            return new MessageView(row.id(), row.sequence(), active == null ? row.text() : active.prompt(), List.of(),
                    null, List.of(), row.createdAt(), active, versions, List.of());
        }
        return new MessageView(row.id(), row.sequence(), row.text(),
                mapper.attachments(employeeId, row.id()).stream().map(this::view).toList(), row.activeReplyId(),
                mapper.replies(employeeId, row.id()).stream().map(stream::view).toList(), row.createdAt(),
                null, List.of(), tree.versions(row));
    }

    private ConversationView view(Conversation row) {
        return new ConversationView(row.id(), row.title(), row.updatedAt(), row.latestStatus());
    }

    private AttachmentView view(Attachment row) {
        String content = "/api/chat/attachments/" + row.id() + "/content?variant=";
        return new AttachmentView(row.id(), row.filename(), row.mediaType(), row.size(), "READY",
                row.thumbnail() ? content + "thumbnail" : null, content + "original");
    }

    private Attachment attachmentRow(String employeeId, String id) {
        Attachment attachment = mapper.attachment(employeeId, id);
        if (attachment == null) throw missing();
        return attachment;
    }

    private Conversation conversation(String employeeId, String id) {
        Conversation chat = mapper.conversation(employeeId, id);
        if (chat == null) throw missing();
        return chat;
    }

    private Reply reply(String employeeId, String id) {
        Reply row = mapper.reply(employeeId, id);
        if (row == null) throw missing();
        return row;
    }

    private Reply pending(String message, String conversation, String employee, int version, String request,
                          boolean thinking, boolean search, long now) {
        return new Reply(id(), message, conversation, employee, version, request, thinking, search, Status.QUEUED,
                "", null, null, 0, now, now);
    }

    private Submitted submitted(Reply reply) {
        return new Submitted(reply.messageId(), reply.id(), reply.status());
    }

    private void lock(String employeeId) {
        if (mapper.lockEmployee(employeeId) == null) {
            throw new ChatFailure(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "请重新登录");
        }
    }

    private void checkIdle(String conversationId) {
        if (mapper.activeReplies(conversationId) > 0) {
            throw new ChatFailure(HttpStatus.CONFLICT, "REPLY_BUSY", "请等待当前回复完成或先停止生成");
        }
    }

    private String requestId(String value) {
        if (value == null || !value.matches("[a-zA-Z0-9_-]{1,80}")) throw bad("客户端请求编号无效");
        return value;
    }

    private String title(String value, boolean optional) {
        if (value == null || value.isBlank()) {
            if (optional) return DEFAULT_TITLE;
            throw bad("请输入会话标题");
        }
        String clean = value.strip();
        if (clean.length() > 120) throw bad("会话标题不能超过 120 字符");
        return clean;
    }

    private long timestamp(Conversation chat) {
        return Math.max(System.currentTimeMillis(), chat.updatedAt() + 1);
    }

    private long positive(String number) {
        try {
            long value = Long.parseLong(number);
            if (value > 0) return value;
        } catch (NumberFormatException ignored) {
            // 数字格式和范围错误使用同一响应。
        }
        throw bad("分页游标无效");
    }

    private void checkLimit(int limit) {
        if (limit < 1 || limit > 50) throw bad("每页数量应在 1 至 50 之间");
    }

    private String id() {
        return UUID.randomUUID().toString();
    }

    private ChatFailure bad(String message) {
        return new ChatFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message);
    }

    private ChatFailure missing() {
        return new ChatFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "对话记录不存在");
    }

    private ChatFailure requestConflict() {
        return new ChatFailure(HttpStatus.CONFLICT, "REQUEST_CONFLICT", "客户端请求编号已用于不同的请求");
    }
}
