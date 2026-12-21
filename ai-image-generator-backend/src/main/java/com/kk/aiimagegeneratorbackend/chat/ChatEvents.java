package com.kk.aiimagegeneratorbackend.chat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.kk.aiimagegeneratorbackend.mapper.ChatMapper;
import com.kk.aiimagegeneratorbackend.model.Chat.ProcessStep;
import com.kk.aiimagegeneratorbackend.model.Chat.Reply;
import com.kk.aiimagegeneratorbackend.model.Chat.ReplyView;
import com.kk.aiimagegeneratorbackend.model.Chat.Source;
import com.kk.aiimagegeneratorbackend.model.Chat.Status;
import com.kk.aiimagegeneratorbackend.model.Chat.ToolStep;

@Component
public class ChatEvents {

    private final ChatMapper mapper;
    private final JsonMapper json;
    private final Map<SseEmitter, Subscription> subscribers = new ConcurrentHashMap<>();

    public ChatEvents(ChatMapper mapper, JsonMapper json) {
        this.mapper = mapper;
        this.json = json;
    }

    public SseEmitter subscribe(Reply row, Runnable authorize) {
        var emitter = new SseEmitter(240_000L);
        emitter.onCompletion(() -> subscribers.remove(emitter));
        emitter.onError(exception -> subscribers.remove(emitter));
        emitter.onTimeout(() -> finish(emitter));
        try {
            ReplyView first = view(row);
            send(emitter, "snapshot", first);
            if (first.status().active()) {
                subscribers.put(emitter, new Subscription(row.employeeId(), authorize, first));
            } else {
                finish(emitter);
            }
        } catch (IOException | IllegalStateException exception) {
            finish(emitter);
        }
        return emitter;
    }

    @Scheduled(fixedDelay = 250)
    void publish() {
        for (var entry : subscribers.entrySet()) {
            SseEmitter emitter = entry.getKey();
            Subscription subscription = entry.getValue();
            ReplyView before = subscription.snapshot;
            Reply row = mapper.reply(subscription.employeeId, before.replyId());
            try {
                if (row == null) {
                    subscription.authorize.run();
                    emitter.send(SseEmitter.event().name("error").data(Map.of("code", "NOT_FOUND")));
                    finish(emitter);
                } else if (row.revision() != before.revision()) {
                    subscription.authorize.run();
                    ReplyView after = view(row);
                    publishChange(emitter, before, after);
                    subscription.snapshot = after;
                    subscription.lastSent = System.currentTimeMillis();
                    if (!after.status().active()) finish(emitter);
                } else if (System.currentTimeMillis() - subscription.lastSent >= 10_000) {
                    subscription.authorize.run();
                    emitter.send(SseEmitter.event().comment("保持连接"));
                    subscription.lastSent = System.currentTimeMillis();
                }
            } catch (IOException | IllegalStateException | ResponseStatusException exception) {
                finish(emitter);
            }
        }
    }

    private void publishChange(SseEmitter emitter, ReplyView before, ReplyView after) throws IOException {
        if (before.status() != after.status() || !before.reasoning().equals(after.reasoning())
                || !before.steps().equals(after.steps()) || !before.process().equals(after.process())
                || !Objects.equals(before.thinkingMillis(), after.thinkingMillis())
                || before.reasoningReceived() != after.reasoningReceived()) {
            send(emitter, "state", after);
        } else if (!before.sources().equals(after.sources())) {
            send(emitter, "sources", after);
        } else if (after.text().startsWith(before.text())) {
            emitter.send(SseEmitter.event().id(Long.toString(after.revision())).name("delta")
                    .data(Map.of("replyId", after.replyId(), "revision", after.revision(),
                            "text", after.text().substring(before.text().length()))));
        } else {
            send(emitter, "snapshot", after);
        }
    }

    public ReplyView view(Reply reply) {
        JsonNode details = details(reply);
        Map<String, Source> results = new LinkedHashMap<>();
        for (JsonNode entry : details.path("tool_sources")) {
            Source source = source(entry);
            if (webUrl(source.url())) results.put(source.url(), source);
        }
        List<Source> sources = new ArrayList<>();
        for (JsonNode annotation : details.path("annotations")) {
            JsonNode citation = annotation.path("url_citation");
            String url = citation.path("url").asText("");
            if (webUrl(url)) {
                Source result = results.get(url);
                String title = result == null ? "" : result.title();
                sources.add(new Source(url, citation.path("title").asText(title), citation.path("start_index").asInt(0),
                        citation.path("end_index").asInt(0), result == null ? "" : result.siteName(),
                        result == null ? "" : result.icon(), result == null ? "" : result.snippet()));
            }
        }
        sources.forEach(source -> results.remove(source.url()));
        sources.addAll(results.values());
        List<ToolStep> steps = new ArrayList<>();
        for (JsonNode step : details.path("tool_steps")) {
            List<Source> entries = new ArrayList<>();
            step.path("results").forEach(entry -> {
                Source result = source(entry);
                if (webUrl(result.url())) entries.add(result);
            });
            steps.add(new ToolStep(step.path("type").asText(""), step.path("name").asText(""),
                    step.path("query").asText(""), step.path("url").asText(""), step.path("group").asInt(0),
                    step.path("action").asText(""), step.path("status").asText(""), entries));
        }
        String reasoning = reply.thinking() ? details.path("visible_reasoning")
                .asText(details.path("reasoning_content").asText("")) : "";
        long started = details.path("thinking_started_at").asLong(0);
        long ended = details.path("thinking_ended_at").asLong(reply.status().active() ? 0 : reply.updatedAt());
        Long duration = started > 0 && ended >= started ? ended - started : null;
        return new ReplyView(reply.id(), reply.version(), reply.status(), reply.answer(),
                sources, reply.errorCode(), reply.revision(),
                reply.thinking(), reply.search(), reply.thinking()
                        && (details.path("reasoning_received").asBoolean(false) || !reasoning.isBlank()),
                reasoning, steps, canContinue(reply, details), duration,
                process(steps, details.path("thought_blocks"), reasoning, reply.status().active()));
    }

    private List<ProcessStep> process(List<ToolStep> calls, JsonNode thoughts, String reasoning, boolean active) {
        Map<Integer, Map<String, ProcessStep>> groups = new TreeMap<>();
        if (thoughts.isObject()) {
            thoughts.properties().forEach(entry -> {
                var group = groups.computeIfAbsent(Integer.parseInt(entry.getKey()), key -> new LinkedHashMap<>());
                group.put("thinking", new ProcessStep("thinking", "", entry.getValue().asText(), List.of()));
            });
        } else if (!reasoning.isBlank()) {
            var group = groups.computeIfAbsent(0, key -> new LinkedHashMap<>());
            group.put("thinking", new ProcessStep("thinking", "", reasoning, List.of()));
        }
        for (ToolStep call : calls) {
            String kind = switch (call.action()) {
                case "open_page", "find_in_page", "read_link" -> "browse";
                case "search" -> "search";
                default -> call.name().equals("deepseek_read_url") ? "browse" : "search";
            };
            String state = call.type().equals("call_started") ? (active ? "pending" : "stopped")
                    : call.status().equals("failed") ? "failed" : "completed";
            List<Source> entries = call.results();
            if (entries.isEmpty() && webUrl(call.url())) {
                entries = List.of(new Source(call.url(), "", 0, 0, "", "", ""));
            }
            var group = groups.computeIfAbsent(call.group(), key -> new LinkedHashMap<>());
            group.merge(kind, new ProcessStep(kind, state, call.query(), entries), this::mergeProcess);
        }
        return groups.values().stream().flatMap(group -> group.values().stream()).toList();
    }

    private ProcessStep mergeProcess(ProcessStep earlier, ProcessStep next) {
        Map<String, Source> sources = new LinkedHashMap<>();
        earlier.sources().forEach(source -> sources.put(source.url(), source));
        next.sources().forEach(source -> sources.put(source.url(), source));
        String state = earlier.state().equals("pending") || next.state().equals("pending") ? "pending"
                : !sources.isEmpty() ? "completed"
                : earlier.state().equals("completed") ? "completed" : next.state();
        return new ProcessStep(earlier.kind(), state, next.text().isBlank() ? earlier.text() : next.text(),
                List.copyOf(sources.values()));
    }

    private Source source(JsonNode value) {
        String icon = value.path("icon").asText("");
        return new Source(value.path("url").asText(""), value.path("title").asText(""), 0, 0,
                value.path("siteName").asText(""), webUrl(icon) ? icon : "", value.path("snippet").asText(""));
    }

    private boolean webUrl(String url) {
        return url.startsWith("https://") || url.startsWith("http://");
    }

    public boolean canContinue(Reply reply) {
        return canContinue(reply, details(reply));
    }

    private boolean canContinue(Reply reply, JsonNode details) {
        return !reply.answer().isBlank() && (reply.status() == Status.STOPPED
                || "length".equals(details.path("finish_reason").asText("")))
                && details.path("tool_steps").isEmpty() && details.path("server_tool_calls").isEmpty();
    }

    private JsonNode details(Reply reply) {
        return reply.providerBlocks() == null ? json.createObjectNode() : json.readTree(reply.providerBlocks());
    }

    private void send(SseEmitter emitter, String name, ReplyView reply) throws IOException {
        emitter.send(SseEmitter.event().id(Long.toString(reply.revision())).name(name).data(reply));
    }

    private void finish(SseEmitter emitter) {
        subscribers.remove(emitter);
        emitter.complete();
    }

    @EventListener(ContextClosedEvent.class)
    void closeSubscriptions() {
        subscribers.keySet().forEach(this::finish);
    }

    private static class Subscription {

        private final String employeeId;
        private final Runnable authorize;
        private ReplyView snapshot;
        private long lastSent = System.currentTimeMillis();

        private Subscription(String employeeId, Runnable authorize, ReplyView snapshot) {
            this.employeeId = employeeId;
            this.authorize = authorize;
            this.snapshot = snapshot;
        }
    }
}
