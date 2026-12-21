package com.kk.aiimagegeneratorbackend.chat;

import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.kk.aiimagegeneratorbackend.mapper.ChatMapper;
import com.kk.aiimagegeneratorbackend.model.Chat.Attachment;
import com.kk.aiimagegeneratorbackend.model.Chat.Message;
import com.kk.aiimagegeneratorbackend.model.Chat.Reply;
import com.kk.aiimagegeneratorbackend.model.Chat.Status;

@Slf4j
@Component
public class ChatReplyWorker {

    private final ChatMapper mapper;
    private final ChatFiles files;
    private final DeepSeekChatClient provider;
    private final JsonMapper json;
    private final Semaphore slots = new Semaphore(4);
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Map<String, Running> running = new ConcurrentHashMap<>();

    public ChatReplyWorker(ChatMapper mapper, ChatFiles files, DeepSeekChatClient provider, JsonMapper json) {
        this.mapper = mapper;
        this.files = files;
        this.provider = provider;
        this.json = json;
    }

    @Scheduled(fixedDelay = 350)
    void dispatch() {
        int available = slots.availablePermits();
        if (available == 0) return;
        for (Reply reply : mapper.queued(available)) {
            if (!slots.tryAcquire()) return;
            boolean submitted = false;
            try {
                if (mapper.claim(reply.id(), System.currentTimeMillis()) == 1) {
                    Running run = new Running(reply.conversationId());
                    running.put(reply.id(), run);
                    executor.execute(() -> generate(reply, run));
                    submitted = true;
                }
            } finally {
                if (!submitted) slots.release();
            }
        }
    }

    @Scheduled(fixedDelay = 60_000)
    void recover() {
        long now = System.currentTimeMillis();
        int interrupted = mapper.recover(now - Duration.ofMinutes(6).toMillis(), now);
        if (interrupted > 0) log.warn("已恢复 {} 条中断的对话回复", interrupted);
    }

    public void cancel(String replyId) {
        Running run = running.get(replyId);
        if (run != null) run.cancel();
    }

    public void cancelConversation(String conversationId) {
        running.values().forEach(run -> {
            if (run.conversationId.equals(conversationId)) run.cancel();
        });
    }

    private void generate(Reply reply, Running run) {
        long started = System.nanoTime();
        try {
            if (!isRunning(reply, run)) return;
            Map<String, Object> input = input(reply, run);
            if (!isRunning(reply, run)) return;
            var result = provider.complete(input, piece -> progress(reply, run, piece),
                    () -> reasoning(reply, run), run::attach);
            if (run.reasoningReceived) result.details().put("reasoning_received", true);
            if (mapper.saveReply(reply.id(), Status.SUCCEEDED, result.answer(), result.details().toString(), null,
                    System.currentTimeMillis()) == 1) {
                log.info("对话回复 {} 已生成，耗时 {} 毫秒，输入令牌 {}，输出令牌 {}", reply.id(),
                        Duration.ofNanos(System.nanoTime() - started).toMillis(),
                        result.details().path("usage").path("prompt_tokens").asLong(0),
                        result.details().path("usage").path("completion_tokens").asLong(0));
            }
        } catch (RuntimeException exception) {
            String code = exception instanceof ChatFailure failure ? failure.code() : "REPLY_FAILED";
            if (mapper.saveReply(reply.id(), Status.FAILED, run.answer.toString(), progressDetails(run), code,
                    System.currentTimeMillis()) == 1) {
                log.warn("对话回复 {} 生成失败，代码 {}，异常类型 {}", reply.id(), code, exception.getClass().getSimpleName());
            }
        } finally {
            running.remove(reply.id());
            slots.release();
        }
    }

    private void progress(Reply reply, Running run, String piece) {
        run.answer.append(piece);
        long now = System.currentTimeMillis();
        if (now - run.publishedAt >= 200) {
            publishProgress(reply, run, now);
        }
    }

    private void reasoning(Reply reply, Running run) {
        if (reply.thinking() && !run.reasoningReceived) {
            run.reasoningReceived = true;
            publishProgress(reply, run, System.currentTimeMillis());
        }
    }

    private void publishProgress(Reply reply, Running run, long now) {
        run.publishedAt = now;
        if (mapper.saveReply(reply.id(), Status.RUNNING, run.answer.toString(), progressDetails(run), null, now) == 0) {
            run.cancel();
        }
    }

    private String progressDetails(Running run) {
        return run.reasoningReceived ? "{\"reasoning_received\":true}" : null;
    }

    private boolean isRunning(Reply reply, Running run) {
        Reply current = mapper.reply(reply.employeeId(), reply.id());
        return !run.cancelled && current != null && current.status() == Status.RUNNING;
    }

    private Map<String, Object> input(Reply reply, Running run) {
        Message target = mapper.message(reply.employeeId(), reply.messageId());
        if (target == null) throw new IllegalStateException("对话消息已移除");
        List<Message> history = new ArrayList<>(mapper.messages(reply.employeeId(), reply.conversationId(), target.sequence(), 30));
        Collections.reverse(history);
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, String> fileIds = new LinkedHashMap<>();
        for (Message message : history) {
            if (message.activeReplyId() == null) continue;
            Reply previous = mapper.reply(reply.employeeId(), message.activeReplyId());
            if (previous == null || previous.status() != Status.SUCCEEDED) continue;
            messages.add(user(message, run, fileIds));
            var assistant = new LinkedHashMap<String, Object>();
            assistant.put("role", "assistant");
            assistant.put("content", previous.answer());
            if (reply.search() && previous.providerBlocks() != null) {
                JsonNode details = json.readTree(previous.providerBlocks());
                for (String field : List.of("reasoning_content", "server_tool_calls")) {
                    if (details.hasNonNull(field)) assistant.put(field, details.path(field));
                }
            }
            messages.add(assistant);
        }
        messages.add(user(target, run, fileIds));
        var request = new LinkedHashMap<String, Object>();
        request.put("model", "deepseek-flash");
        request.put("stream", true);
        request.put("stream_options", Map.of("include_usage", true));
        request.put("messages", messages);
        request.put("thinking", Map.of("type", reply.thinking() ? "enabled" : "disabled"));
        if (reply.thinking()) request.put("reasoning_effort", "high");
        if (reply.search()) request.put("tools", List.of(Map.of("type", "deepseek_web_search")));
        return request;
    }

    private Map<String, Object> user(Message message, Running run, Map<String, String> fileIds) {
        List<Attachment> attachments = mapper.attachments(message.employeeId(), message.id());
        if (attachments.isEmpty()) return Map.of("role", "user", "content", message.text());
        var blocks = new ArrayList<Map<String, String>>();
        if (!message.text().isBlank()) blocks.add(Map.of("type", "text", "text", message.text()));
        for (Attachment attachment : attachments) {
            if (run.cancelled) throw new IllegalStateException("对话已停止");
            blocks.add(Map.of("type", "file", "file_id", fileIds.computeIfAbsent(attachment.id(),
                    id -> providerFile(attachment))));
        }
        return Map.of("role", "user", "content", blocks);
    }

    private String providerFile(Attachment attachment) {
        if (attachment.providerExpiresAt() == null || attachment.providerExpiresAt() > System.currentTimeMillis() + 60_000) {
            return attachment.providerFileId();
        }
        var uploaded = provider.upload(files.content(attachment, "original").path(), attachment.filename(),
                attachment.mediaType(), files.purpose(attachment.filename()));
        if (mapper.updateProviderFile(attachment.employeeId(), attachment.id(), uploaded.id(), uploaded.expiresAt()) == 0) {
            provider.deleteFile(uploaded.id());
            throw new IllegalStateException("附件已移除");
        }
        return uploaded.id();
    }

    @PreDestroy
    void shutdown() {
        running.values().forEach(Running::cancel);
        executor.shutdownNow();
    }

    private static class Running {

        private final String conversationId;
        private final StringBuilder answer = new StringBuilder();
        private volatile InputStream stream;
        private volatile boolean cancelled;
        private boolean reasoningReceived;
        private long publishedAt;

        private Running(String conversationId) {
            this.conversationId = conversationId;
        }

        private void attach(InputStream stream) {
            this.stream = stream;
            if (cancelled) DeepSeekChatClient.close(stream);
        }

        private void cancel() {
            cancelled = true;
            InputStream active = stream;
            if (active != null) DeepSeekChatClient.close(active);
        }
    }
}
