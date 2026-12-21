package com.kk.aiimagegeneratorbackend.chat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Slf4j
@Component
public class DeepSeekChatClient {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor();
    private final JsonMapper json;
    private final String origin;
    private final String apiKey;

    public DeepSeekChatClient(JsonMapper json, @Value("${chat.deepseek-url}") String origin,
                              @Value("${chat.deepseek-key}") String apiKey) {
        this.json = json;
        this.origin = origin.replaceFirst("/+$", "");
        this.apiKey = apiKey;
    }

    public void requireAvailable() {
        if (apiKey.isBlank()) {
            throw new ChatFailure(HttpStatus.SERVICE_UNAVAILABLE, "CHAT_UNAVAILABLE", "对话服务暂未配置");
        }
    }

    public Uploaded upload(Path path, String filename, String mediaType, String purpose) {
        JsonNode response = object(multipart("/files", path, filename, mediaType, purpose));
        String id = response.path("id").asText("");
        if (!id.matches("[a-zA-Z0-9_-]{1,160}")) {
            throw protocol();
        }
        Long expiresAt = response.hasNonNull("expires_at") ? response.path("expires_at").asLong() * 1000 : null;
        return new Uploaded(id, expiresAt);
    }

    public void deleteFile(String id) {
        try {
            var request = request("/files/" + id).timeout(Duration.ofSeconds(10)).DELETE().build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, exception) -> {
                if (exception != null) {
                    log.warn("删除对话上游附件失败，类型 {}", exception.getClass().getSimpleName());
                } else if (response.statusCode() >= 400 && response.statusCode() != 404) {
                    log.warn("删除对话上游附件失败，状态 {}", response.statusCode());
                }
            });
        } catch (ChatFailure exception) {
            log.warn("删除对话上游附件失败，类型 {}", exception.getClass().getSimpleName());
        }
    }

    public String transcribe(Path path) {
        JsonNode response = object(multipart("/v1/tools/asr", path, "recording.wav", "audio/wav", null));
        if (!response.path("text").isString()) {
            throw protocol();
        }
        return response.path("text").asText();
    }

    public InputStream readAloud(String text, String voice) {
        if (!"stella".equals(voice) && !"tide".equals(voice)) {
            throw new ChatFailure(HttpStatus.BAD_REQUEST, "VOICE_INVALID", "请选择支持的朗读音色");
        }
        var body = Map.of("text", text, "voice_id", voice, "format", "pcm", "filter_markdown", true);
        var request = request("/v1/tools/tts").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 400) close(response.body());
            checkStatus(response.statusCode());
            return response.body();
        } catch (HttpTimeoutException exception) {
            throw timeout();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw interrupted();
        } catch (IOException exception) {
            throw unavailable();
        }
    }

    private HttpRequest multipart(String route, Path path, String filename, String mediaType, String purpose) {
        String boundary = "curtain-" + UUID.randomUUID();
        var parts = new ArrayList<HttpRequest.BodyPublisher>();
        if (purpose != null) {
            parts.add(part(boundary, "purpose", purpose));
            parts.add(part(boundary, "expires_after[anchor]", "created_at"));
            parts.add(part(boundary, "expires_after[seconds]", "2592000"));
        }
        parts.add(HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + mediaType + "\r\n\r\n"));
        try {
            parts.add(HttpRequest.BodyPublishers.ofFile(path));
        } catch (IOException exception) {
            throw new ChatFailure(HttpStatus.INTERNAL_SERVER_ERROR, "ATTACHMENT_IO", "无法读取待上传的文件");
        }
        parts.add(HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        return request(route).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(parts.toArray(HttpRequest.BodyPublisher[]::new))).build();
    }

    private HttpRequest.BodyPublisher part(String boundary, String name, String value) {
        return HttpRequest.BodyPublishers.ofString("--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n");
    }

    private HttpRequest.Builder request(String route) {
        requireAvailable();
        return HttpRequest.newBuilder(URI.create(origin + route)).timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + apiKey);
    }

    private JsonNode object(HttpRequest request) {
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            checkStatus(response.statusCode());
            return json.readTree(response.body());
        } catch (HttpTimeoutException exception) {
            throw timeout();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw interrupted();
        } catch (IOException exception) {
            throw unavailable();
        } catch (JacksonException exception) {
            throw protocol();
        }
    }

    public String rewriteImagePrompt(String text, boolean hasBase, int referenceCount) {
        String instructions = """
                你负责将用户的图片生成要求改写为可直接交给图像模型的中文提示词。
                保留用户指定的主体、品牌文字、材质、颜色、数量、否定要求和画面约束。
                用户要求编辑已有成图或参考照片时，仅调整指定内容，保留其余构图、物体和光线。
                输入中会说明图片用途，按照顺序引用图片。未看到图片像素，不推断图中的内容。
                不添加与需求无关的物体、人物或文字。直接描述生成或编辑目标。
                只返回 JSON 对象，格式为 {"prompt":"改写后的中文提示词"}。
                """;
        var input = Map.of(
                "model", "deepseek-flash",
                "stream", false,
                "thinking", Map.of("type", "disabled"),
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(Map.of("role", "system", "content", instructions),
                        Map.of("role", "user", "content", json.writeValueAsString(Map.of(
                                "用户要求", text, "首图为已有成图", hasBase, "附加参考图片数量", referenceCount)))));
        HttpRequest request = request("/chat/completions").timeout(Duration.ofSeconds(45))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(input))).build();
        JsonNode choice = object(request).path("choices").path(0);
        try {
            String content = choice.path("message").path("content").asText("");
            if (!"stop".equals(choice.path("finish_reason").asText()) || content.isBlank()) throw protocol();
            String prompt = json.readTree(content).path("prompt").asText("").strip();
            if (prompt.isEmpty() || prompt.length() > 1600) throw protocol();
            return prompt;
        } catch (JacksonException exception) {
            throw protocol();
        }
    }

    public Result complete(Map<String, Object> input, boolean continuation, Consumer<String> partial,
                           Consumer<String> reasoningReceived, Consumer<JsonNode> toolEvent,
                           Consumer<InputStream> activeStream) {
        try {
            String route = continuation && !origin.endsWith("/beta") ? "/beta/chat/completions" : "/chat/completions";
            HttpRequest request = request(route).header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(input))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream stream = response.body()) {
                checkStatus(response.statusCode());
                activeStream.accept(stream);
                var expired = new AtomicBoolean();
                var timer = timeouts.schedule(() -> {
                    expired.set(true);
                    close(stream);
                }, 3, TimeUnit.MINUTES);
                try {
                    Result result = readStream(stream, partial, reasoningReceived, toolEvent);
                    if (expired.get()) throw timeout();
                    return result;
                } catch (IOException | ChatFailure exception) {
                    if (expired.get()) throw timeout();
                    throw exception;
                } finally {
                    timer.cancel(false);
                }
            }
        } catch (HttpTimeoutException exception) {
            throw timeout();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw interrupted();
        } catch (IOException exception) {
            throw unavailable();
        } catch (JacksonException exception) {
            throw protocol();
        }
    }

    private Result readStream(InputStream stream, Consumer<String> partial, Consumer<String> reasoningReceived,
                              Consumer<JsonNode> toolEvent) throws IOException {
        var answer = new StringBuilder();
        var reasoning = new StringBuilder();
        var details = json.createObjectNode();
        var event = new StringBuilder();
        var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        String finish = "";
        boolean done = false;
        for (String line; (line = reader.readLine()) != null; ) {
            if (line.startsWith("data:")) {
                if (!event.isEmpty()) event.append('\n');
                event.append(line.substring(5).stripLeading());
            }
            if (!line.isEmpty() || event.isEmpty()) continue;
            if ("[DONE]".contentEquals(event)) {
                done = true;
                break;
            }
            JsonNode chunk = json.readTree(event.toString());
            event.setLength(0);
            if (chunk.hasNonNull("error")) throw protocol();
            JsonNode choice = chunk.path("choices").path(0);
            JsonNode delta = choice.path("delta");
            if (choice.hasNonNull("finish_reason")) finish = choice.path("finish_reason").asText();
            String thought = delta.path("reasoning_content").asText("");
            if (!thought.isEmpty()) reasoningReceived.accept(thought);
            reasoning.append(thought);
            if (delta.hasNonNull("content")) {
                String piece = delta.path("content").asText();
                answer.append(piece);
                partial.accept(piece);
            }
            JsonNode step = choice.path("server_tool_event");
            if (step.isObject()) toolEvent.accept(step);
            if ("step_reasoning_done".equals(step.path("type").asText(""))) {
                // 前置步骤的思考已包含在最终工具调用中，顶层只保存最后一步。
                reasoning.setLength(0);
            }
            for (String field : new String[]{"annotations", "server_tool_calls"}) {
                if (delta.hasNonNull(field)) details.set(field, delta.path(field));
            }
            if (chunk.hasNonNull("usage")) details.set("usage", chunk.path("usage"));
        }
        if (!done || finish.isEmpty()) throw protocol();
        if (!finish.equals("stop") && !finish.equals("length")) {
            throw new ChatFailure(HttpStatus.BAD_GATEWAY, "UPSTREAM_INCOMPLETE", "模型未完成本次回答");
        }
        if (!reasoning.isEmpty()) details.put("reasoning_content", reasoning.toString());
        details.put("finish_reason", finish);
        return new Result(answer.toString(), details);
    }

    private void checkStatus(int status) {
        if (status >= 200 && status < 300) return;
        log.warn("对话上游请求失败，状态 {}", status);
        switch (status) {
            case 400, 404, 422 -> throw new ChatFailure(HttpStatus.BAD_GATEWAY, "UPSTREAM_INPUT", "模型服务未接受本次请求");
            case 402 -> throw new ChatFailure(HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_BALANCE", "模型服务余额不足");
            case 413 -> throw new ChatFailure(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "文件超出模型服务的大小限制");
            case 429 -> throw new ChatFailure(HttpStatus.TOO_MANY_REQUESTS, "UPSTREAM_RATE_LIMIT", "模型服务繁忙，请稍后重试");
            case 408, 504 -> throw timeout();
            default -> throw unavailable();
        }
    }

    private ChatFailure protocol() {
        return new ChatFailure(HttpStatus.BAD_GATEWAY, "UPSTREAM_PROTOCOL", "模型服务未返回完整结果");
    }

    private ChatFailure unavailable() {
        return new ChatFailure(HttpStatus.BAD_GATEWAY, "UPSTREAM_UNAVAILABLE", "暂时无法连接模型服务");
    }

    private ChatFailure timeout() {
        return new ChatFailure(HttpStatus.GATEWAY_TIMEOUT, "UPSTREAM_TIMEOUT", "模型服务响应超时");
    }

    private ChatFailure interrupted() {
        return new ChatFailure(HttpStatus.SERVICE_UNAVAILABLE, "REPLY_INTERRUPTED", "对话请求已中断");
    }

    public static void close(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // 关闭失败时，调用线程仍可结束处理。
        }
    }

    @PreDestroy
    void shutdown() {
        timeouts.shutdownNow();
    }

    public record Uploaded(String id, Long expiresAt) {
    }

    public record Result(String answer, ObjectNode details) {
    }
}
