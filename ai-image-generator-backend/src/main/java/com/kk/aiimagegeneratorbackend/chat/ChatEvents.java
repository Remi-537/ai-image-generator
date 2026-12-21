package com.kk.aiimagegeneratorbackend.chat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import com.kk.aiimagegeneratorbackend.model.Chat.Reply;
import com.kk.aiimagegeneratorbackend.model.Chat.ReplyView;
import com.kk.aiimagegeneratorbackend.model.Chat.Source;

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
        if (before.status() != after.status() || before.reasoningReceived() != after.reasoningReceived()) {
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
        JsonNode details = reply.providerBlocks() == null ? json.createObjectNode() : json.readTree(reply.providerBlocks());
        List<Source> sources = new ArrayList<>();
        for (JsonNode annotation : details.path("annotations")) {
            JsonNode citation = annotation.path("url_citation");
            String url = citation.path("url").asText("");
            if (url.startsWith("https://") || url.startsWith("http://")) {
                sources.add(new Source(url, citation.path("title").asText(""), citation.path("start_index").asInt(0),
                        citation.path("end_index").asInt(0)));
            }
        }
        return new ReplyView(reply.id(), reply.version(), reply.status(), reply.answer(),
                sources, reply.errorCode(), reply.revision(),
                reply.thinking(), reply.search(), reply.thinking()
                        && (details.path("reasoning_received").asBoolean(false) || details.hasNonNull("reasoning_content")));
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
