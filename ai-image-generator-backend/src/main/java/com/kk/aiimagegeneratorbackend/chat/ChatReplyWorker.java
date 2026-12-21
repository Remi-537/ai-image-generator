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
import tools.jackson.databind.node.ObjectNode;

import com.kk.aiimagegeneratorbackend.mapper.ChatMapper;
import com.kk.aiimagegeneratorbackend.model.Chat.Attachment;
import com.kk.aiimagegeneratorbackend.model.Chat.Message;
import com.kk.aiimagegeneratorbackend.model.Chat.Reply;
import com.kk.aiimagegeneratorbackend.model.Chat.Source;
import com.kk.aiimagegeneratorbackend.model.Chat.Status;
import com.kk.aiimagegeneratorbackend.model.Chat.ToolStep;

@Slf4j
@Component
public class ChatReplyWorker {

    private final ChatMapper mapper;
    private final ChatFiles files;
    private final DeepSeekChatClient provider;
    private final JsonMapper json;
    private final ChatTimeline timeline;
    private final Semaphore slots = new Semaphore(4);
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Map<String, Running> running = new ConcurrentHashMap<>();

    public ChatReplyWorker(ChatMapper mapper, ChatFiles files, DeepSeekChatClient provider, JsonMapper json,
                           ChatTimeline timeline) {
        this.mapper = mapper;
        this.files = files;
        this.provider = provider;
        this.json = json;
        this.timeline = timeline;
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
            boolean continuation = !reply.answer().isBlank();
            if (continuation && reply.providerBlocks() != null) {
                run.continuedFrom = json.readTree(reply.providerBlocks()).path("continued_from").asText("");
            }
            run.answer.append(reply.answer());
            Map<String, Object> input = input(reply, run, continuation);
            if (!isRunning(reply, run)) return;
            var result = provider.complete(input, continuation, piece -> progress(reply, run, piece),
                    piece -> reasoning(reply, run, piece), step -> tool(reply, run, step), run::attach);
            writeProgressDetails(result.details(), run);
            if (mapper.saveReply(reply.id(), Status.SUCCEEDED, run.answer.toString(), result.details().toString(), null,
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
        if (run.thinkingStartedAt > 0 && run.thinkingEndedAt == 0 && !piece.isBlank()) {
            run.thinkingEndedAt = now;
        }
        if (now - run.publishedAt >= 200) {
            publishProgress(reply, run, now);
        }
    }

    private void reasoning(Reply reply, Running run, String piece) {
        if (!reply.thinking()) return;
        long now = System.currentTimeMillis();
        if (run.thinkingStartedAt == 0) run.thinkingStartedAt = now;
        run.thought.append(piece);
        if (!run.thought.toString().isBlank()
                && (!run.reasoningReceived || now - run.publishedAt >= 300)) {
            run.reasoningReceived = true;
            publishProgress(reply, run, now);
        }
    }

    private void tool(Reply reply, Running run, JsonNode step) {
        String type = step.path("type").asText("");
        int group = step.path("step").asInt(0);
        long now = System.currentTimeMillis();
        if (reply.thinking() && run.thinkingStartedAt == 0) run.thinkingStartedAt = now;
        if (type.equals("step_reasoning_done")) {
            String segment = run.thought.substring(run.thoughtStart).strip();
            if (!segment.isEmpty()) {
                run.completedThoughts.put(group, segment);
                run.thought.append("\n\n");
            }
            run.thoughtStart = run.thought.length();
            run.nextThoughtGroup = group + 1;
            return;
        }
        if (!type.equals("call_started") && !type.equals("call_completed")) return;
        JsonNode call = step.path("call");
        JsonNode action = call.path("action");
        String key = group + ":" + call.path("index").asText("");
        ToolStep previous = run.steps.get(key);
        String name = call.path("type").asText(previous == null ? "" : previous.name());
        String actionType = action.path("type").asText(previous == null ? "" : previous.action());
        String query = action.path("query").asText("");
        if (query.isEmpty() && action.path("queries").isArray()) {
            List<String> queries = new ArrayList<>();
            action.path("queries").forEach(value -> queries.add(value.asText("")));
            query = String.join("、", queries);
        }
        if (query.isEmpty() && previous != null) query = previous.query();
        String url = action.path("url").asText(previous == null ? "" : previous.url());
        List<Source> results = new ArrayList<>();
        call.path("sources").forEach(source -> addToolSource(run, results, source));
        addToolSource(run, results, call.path("page"));
        String resultStatus = call.path("status").asText(call.hasNonNull("error") ? "failed" : "");
        run.steps.put(key, new ToolStep(type, name, query, url, group, actionType, resultStatus, results));
        publishProgress(reply, run, now);
    }

    private void addToolSource(Running run, List<Source> results, JsonNode source) {
        String url = source.path("url").asText("");
        if (url.startsWith("https://") || url.startsWith("http://")) {
            Source item = new Source(url, source.path("title").asText(""), 0, 0,
                    source.path("site_name").asText(""), source.path("site_icon").asText(""), source.path("snippet").asText(""));
            results.add(item);
            run.toolSources.merge(url, item, (before, after) -> after.icon().isBlank() ? before : after);
        }
    }

    private void publishProgress(Reply reply, Running run, long now) {
        run.publishedAt = now;
        if (mapper.saveReply(reply.id(), Status.RUNNING, run.answer.toString(), progressDetails(run), null, now) == 0) {
            run.cancel();
        }
    }

    private String progressDetails(Running run) {
        var details = json.createObjectNode();
        writeProgressDetails(details, run);
        return details.isEmpty() ? null : details.toString();
    }

    private void writeProgressDetails(ObjectNode details, Running run) {
        if (!run.continuedFrom.isEmpty()) details.put("continued_from", run.continuedFrom);
        if (run.reasoningReceived) {
            details.put("reasoning_received", true);
            details.put("visible_reasoning", run.thought.toString());
        }
        if (run.thinkingStartedAt > 0) details.put("thinking_started_at", run.thinkingStartedAt);
        if (run.thinkingEndedAt > 0) details.put("thinking_ended_at", run.thinkingEndedAt);
        Map<Integer, String> thoughts = new LinkedHashMap<>(run.completedThoughts);
        String fragment = run.thought.substring(run.thoughtStart).strip();
        if (!fragment.isEmpty()) thoughts.put(run.nextThoughtGroup, fragment);
        if (!thoughts.isEmpty()) details.set("thought_blocks", json.valueToTree(thoughts));
        if (!run.steps.isEmpty()) details.set("tool_steps", json.valueToTree(run.steps.values()));
        if (!run.toolSources.isEmpty()) details.set("tool_sources", json.valueToTree(run.toolSources.values()));
    }

    private boolean isRunning(Reply reply, Running run) {
        Reply current = mapper.reply(reply.employeeId(), reply.id());
        return !run.cancelled && current != null && current.status() == Status.RUNNING;
    }

    private Map<String, Object> input(Reply reply, Running run, boolean continuation) {
        Message target = mapper.message(reply.employeeId(), reply.messageId());
        if (target == null) throw new IllegalStateException("对话消息已移除");
        var tree = timeline.load(reply.employeeId(), reply.conversationId());
        List<Message> path = tree.path(target.id());
        List<Message> history = new ArrayList<>(path.stream().skip(1).limit(30).toList());
        Collections.reverse(history);
        List<Map<String, Object>> messages = new ArrayList<>();
        Map<String, String> fileIds = new LinkedHashMap<>();
        for (Message message : history) {
            int childIndex = path.indexOf(message) - 1;
            String previousId = tree.links().get(path.get(childIndex).id()).parentReplyId();
            if (previousId == null) continue;
            Reply previous = mapper.reply(reply.employeeId(), previousId);
            if (previous == null || previous.answer().isBlank()
                    || previous.status() != Status.SUCCEEDED && previous.status() != Status.STOPPED) continue;
            messages.add(user(message, run, fileIds));
            var assistant = new LinkedHashMap<String, Object>();
            assistant.put("role", "assistant");
            assistant.put("content", previous.answer());
            if (!continuation && previous.providerBlocks() != null) {
                JsonNode details = json.readTree(previous.providerBlocks());
                for (String field : List.of("reasoning_content", "server_tool_calls")) {
                    if (details.hasNonNull(field)) assistant.put(field, details.path(field));
                }
            }
            messages.add(assistant);
        }
        messages.add(user(target, run, fileIds));
        if (continuation) messages.add(Map.of("role", "assistant", "content", reply.answer(), "prefix", true));
        var request = new LinkedHashMap<String, Object>();
        request.put("model", "deepseek-flash");
        request.put("stream", true);
        request.put("stream_options", Map.of("include_usage", true));
        request.put("messages", messages);
        request.put("thinking", Map.of("type", reply.thinking() ? "enabled" : "disabled"));
        if (reply.thinking()) request.put("reasoning_effort", "high");
        if (!continuation) request.put("tools", reply.search()
                ? List.of(Map.of("type", "deepseek_web_search"), Map.of("type", "deepseek_read_url"))
                : List.of(Map.of("type", "deepseek_read_url")));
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
        private final StringBuilder thought = new StringBuilder();
        private final Map<String, ToolStep> steps = new LinkedHashMap<>();
        private final Map<String, Source> toolSources = new LinkedHashMap<>();
        private final Map<Integer, String> completedThoughts = new LinkedHashMap<>();
        private volatile InputStream stream;
        private volatile boolean cancelled;
        private boolean reasoningReceived;
        private int thoughtStart;
        private int nextThoughtGroup;
        private long thinkingStartedAt;
        private long thinkingEndedAt;
        private String continuedFrom = "";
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
