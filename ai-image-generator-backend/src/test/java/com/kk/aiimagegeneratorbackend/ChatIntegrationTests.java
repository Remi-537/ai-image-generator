package com.kk.aiimagegeneratorbackend;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.kk.aiimagegeneratorbackend.service.EmployeeService;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:chat_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "chat.deepseek-key=chat-test-key"
})
class ChatIntegrationTests {

    private static final JsonMapper JSON = new JsonMapper();
    private static final AtomicInteger UPLOADS = new AtomicInteger();
    private static final AtomicInteger COMPLETIONS = new AtomicInteger();
    private static final AtomicReference<JsonNode> LAST_CHAT = new AtomicReference<>();
    private static final AtomicReference<JsonNode> LAST_IMAGE = new AtomicReference<>();
    private static final AtomicInteger IMAGES = new AtomicInteger();
    private static final AtomicReference<String> LAST_UPLOAD = new AtomicReference<>();
    private static final AtomicReference<String> AUTHORIZATION = new AtomicReference<>();
    private static final AtomicReference<String> BETA_HEADER = new AtomicReference<>();
    private static final CountDownLatch RELEASE_THINKING = new CountDownLatch(1);
    private static final CountDownLatch RELEASE_STOP = new CountDownLatch(1);
    private static final HttpServer PROVIDER = provider();

    @TempDir
    static Path storage;

    @LocalServerPort
    int port;

    @Autowired
    EmployeeService employees;

    @Autowired
    JdbcTemplate database;

    private final HttpClient client = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        String schema = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8)
                .replaceAll("(?im)^\\h*(?:CREATE DATABASE|USE)\\h+[^;]+;\\h*(?:\\R|$)", "")
                .replace("scene_id VARCHAR(36),", "scene_id VARCHAR(36) NOT NULL,");
        Path sql = Files.writeString(storage.resolve("schema-chat-test.sql"), schema);
        registry.add("spring.sql.init.schema-locations", () -> sql.toUri().toString());
        registry.add("curtain.storage", storage::toString);
        registry.add("chat.deepseek-url", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort());
        registry.add("curtain.provider-url", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort());
        registry.add("curtain.provider-key", () -> "qwen-test-key");
    }

    @AfterAll
    static void shutdown() {
        RELEASE_THINKING.countDown();
        RELEASE_STOP.countDown();
        PROVIDER.stop(0);
    }

    @Test
    void keepsChatPrivateAndRestoresStreamingRepliesAndAttachments() throws Exception {
        employees.initializeAdministrator("chat-admin", "chat-admin-password".toCharArray());
        String admin = login("chat-admin", "chat-admin-password");
        String employeeId = json("POST", "/employees", admin, Map.of("username", "chat-employee",
                "displayName", "店员", "password", "employee-password"), 201).path("id").asText();
        String firstDevice = login("chat-employee", "employee-password");
        String otherLogin = login("chat-employee", "employee-password");
        assertFalse(firstDevice.equals(otherLogin));
        String employeePath = "/employees/" + employeeId;
        json("GET", "/session", firstDevice, null, 200);
        json("GET", "/session", otherLogin, null, 200);
        json("POST", employeePath + "/kickout", firstDevice, null, 403);
        json("POST", employeePath + "/kickout", admin, null, 204);
        json("GET", "/session", firstDevice, null, 401);
        json("GET", "/session", otherLogin, null, 401);
        String employee = login("chat-employee", "employee-password");
        json("GET", "/session", employee, null, 200);
        String token = employee.substring("satoken=".length());
        exchange(request("/session", null).header("Authorization", "Bearer " + token).GET().build(), 401);
        exchange(request("/session", null).header("satoken", token).GET().build(), 401);
        json("GET", "/session?satoken=" + token, null, null, 401);
        String chat = json("POST", "/chat/conversations", employee, Map.of(), 201).path("id").asText();
        String strangerChat = json("POST", "/chat/conversations", admin, Map.of(), 201).path("id").asText();
        json("GET", "/chat/conversations/" + chat + "/messages", admin, null, 404);
        json("GET", "/chat/conversations", null, null, 401);
        assertEquals(chat, json("GET", "/chat/conversations?limit=1", employee, null, 200)
                .path("items").path(0).path("id").asText());

        byte[] image = png();
        JsonNode picture = upload("/chat/attachments", employee, "现场.png", "image/png", image, 201);
        String pictureId = picture.path("attachmentId").asText();
        assertEquals("READY", picture.path("status").asText());
        assertTrue(LAST_UPLOAD.get().indexOf("name=\"purpose\"") < LAST_UPLOAD.get().indexOf("name=\"file\""));
        assertTrue(LAST_UPLOAD.get().contains("user_data"));
        assertArrayEquals(image, exchange(request(picture.path("downloadUrl").asText().substring(4), employee)
                .GET().build(), 200).body());
        assertEquals(320, ImageIO.read(new java.io.ByteArrayInputStream(exchange(
                request(picture.path("thumbnailUrl").asText().substring(4), employee).GET().build(), 200).body())).getWidth());
        json("GET", "/chat/attachments/" + pictureId, admin, null, 404);
        json("POST", "/chat/conversations/" + strangerChat + "/messages", admin,
                Map.of("clientRequestId", "cross-account", "attachmentIds", List.of(pictureId)), 404);

        JsonNode document = upload("/chat/attachments", employee, "要求.pdf", "application/pdf",
                "%PDF-1.4\n".getBytes(StandardCharsets.UTF_8), 201);
        assertTrue(LAST_UPLOAD.get().contains("rich_layout_recognition"));
        assertTrue(document.path("thumbnailUrl").isNull());
        upload("/chat/attachments", employee, "禁止.exe", "application/octet-stream", new byte[]{1}, 415);
        JsonNode voice = upload("/chat/voice/transcriptions", employee, "recording.wav", "audio/wav", wav(), 200);
        assertEquals("窗纱用暖白色", voice.path("text").asText());
        assertTrue(json("GET", "/chat/conversations/" + chat + "/messages", employee, null, 200).path("items").isEmpty());

        String messages = "/chat/conversations/" + chat + "/messages";
        Map<String, ?> first = Map.of("clientRequestId", "message-one", "text", "请推荐搭配",
                "attachmentIds", List.of(pictureId, document.path("attachmentId").asText()), "thinking", true, "search", true);
        JsonNode submitted = json("POST", messages, employee, first, 202);
        String reply = submitted.path("replyId").asText();
        String message = submitted.path("messageId").asText();
        assertEquals(reply, json("POST", messages, employee, first, 202).path("replyId").asText());
        json("POST", messages, employee, Map.of("clientRequestId", "message-one", "text", "不同的内容"), 409);
        json("GET", "/chat/replies/" + reply + "/events", admin, null, 404);
        var thinkingStream = client.send(request("/chat/replies/" + reply + "/events", employee).GET().build(),
                HttpResponse.BodyHandlers.ofLines());
        assertEquals(200, thinkingStream.statusCode());
        try (var lines = thinkingStream.body()) {
            List<String> events = assertTimeoutPreemptively(Duration.ofSeconds(7), () -> lines.peek(line -> {
                if (line.contains("\"reasoningReceived\":true")) RELEASE_THINKING.countDown();
            }).toList());
            assertTrue(events.stream().anyMatch(line -> line.startsWith("data:")
                    && line.contains("\"status\":\"RUNNING\"") && line.contains("\"reasoningReceived\":true")
                    && line.contains("\"text\":\"\"")));
            assertTrue(events.stream().anyMatch(line -> line.contains("\"reasoning\":\"先搜索参考资料")));
        } finally {
            RELEASE_THINKING.countDown();
        }
        JsonNode completed = awaitReply(messages, employee, "SUCCEEDED");
        assertEquals("可以选暖白纱。", completed.path("text").asText());
        assertTrue(completed.path("reasoningReceived").asBoolean());
        assertEquals("https://example.com/curtains", completed.path("sources").path(0).path("url").asText());
        assertEquals("窗帘样式", completed.path("steps").path(0).path("query").asText());
        JsonNode process = completed.path("process");
        assertEquals("先搜索参考资料", process.path(0).path("text").asText());
        assertEquals("search", process.path(1).path("kind").asText());
        assertEquals("https://example.com/icon.png", process.path(1).path("sources").path(0).path("icon").asText());
        assertEquals("browse", process.path(2).path("kind").asText());
        assertEquals("窗帘搭配", process.path(2).path("sources").path(0).path("title").asText());
        assertEquals("需要选择透光材质", process.path(3).path("text").asText());
        assertTrue(completed.path("thinkingMillis").isNumber());
        exchange(request("/chat/replies/" + reply + "/audio", admin).GET().build(), 404);
        assertEquals(4, exchange(request("/chat/replies/" + reply + "/audio", employee).GET().build(), 200).body().length);
        assertEquals(1, COMPLETIONS.get());
        JsonNode request = LAST_CHAT.get();
        assertEquals("deepseek-flash", request.path("model").asText());
        assertEquals("enabled", request.path("thinking").path("type").asText());
        assertEquals("high", request.path("reasoning_effort").asText());
        assertEquals("deepseek_web_search", request.path("tools").path(0).path("type").asText());
        assertEquals("file-test-1", request.path("messages").path(0).path("content").path(1).path("file_id").asText());
        assertEquals("Bearer chat-test-key", AUTHORIZATION.get());
        assertNull(BETA_HEADER.get());

        String secondDevice = login("chat-employee", "employee-password");
        String replay = new String(exchange(request("/chat/replies/" + reply + "/events", secondDevice)
                .GET().build(), 200).body(), StandardCharsets.UTF_8);
        assertTrue(replay.contains("event:snapshot"));
        assertTrue(replay.contains("可以选暖白纱。"));
        json("POST", "/chat/messages/" + message + "/replies", secondDevice, Map.of("clientRequestId", "regenerate"), 202);
        awaitReply(messages, secondDevice, "SUCCEEDED");
        JsonNode versions = json("GET", messages, secondDevice, null, 200).path("items").path(0).path("replies");
        assertEquals(2, versions.size());
        assertEquals(2, versions.path(1).path("version").asInt());

        JsonNode ongoing = json("POST", messages, secondDevice,
                Map.of("clientRequestId", "stop-message", "text", "测试停止", "search", true), 202);
        JsonNode partial = awaitReply(messages, secondDevice, "RUNNING", "保留这段");
        assertEquals("保留这段", partial.path("text").asText());
        assertFalse(partial.path("reasoningReceived").asBoolean());
        json("POST", messages, secondDevice, Map.of("clientRequestId", "queue-conflict", "text", "并发提交"), 409);
        String ongoingPath = "/chat/replies/" + ongoing.path("replyId").asText();
        var stream = client.send(request(ongoingPath + "/events", secondDevice).GET().build(),
                HttpResponse.BodyHandlers.ofLines());
        assertEquals(200, stream.statusCode());
        try (var lines = stream.body()) {
            JsonNode stopped = json("POST", ongoingPath + "/stop", secondDevice, null, 200);
            assertEquals("STOPPED", stopped.path("status").asText());
            assertEquals("保留这段", stopped.path("text").asText());
            List<String> events = assertTimeoutPreemptively(Duration.ofSeconds(5), lines::toList);
            assertTrue(events.stream().anyMatch(line -> line.startsWith("data:") && line.contains("\"status\":\"STOPPED\"")));
        }
        RELEASE_STOP.countDown();
        var context = LAST_CHAT.get().path("messages");
        assertEquals("disabled", LAST_CHAT.get().path("thinking").path("type").asText());
        assertFalse(LAST_CHAT.get().has("reasoning_effort"));
        assertEquals("需要选择透光材质", context.path(1).path("reasoning_content").asText());
        assertTrue(context.path(1).path("server_tool_calls").isArray());
        assertFalse(LAST_CHAT.get().has("anthropic_version"));

        verifyTextBranches(secondDevice, messages, message, ongoing.path("messageId").asText(), ongoingPath);

        json("DELETE", "/chat/conversations/" + chat, secondDevice, null, 204);
        json("GET", messages, secondDevice, null, 404);
        json("GET", "/chat/attachments/" + pictureId, secondDevice, null, 404);
        json("GET", "/chat/conversations/" + strangerChat + "/messages", admin, null, 200);

        String kept = json("POST", "/chat/conversations", secondDevice, Map.of("title", "保留的工作记录"), 201)
                .path("id").asText();
        assertEquals("店员", json("GET", employeePath, admin, null, 200).path("displayName").asText());
        json("PATCH", employeePath, secondDevice, Map.of("username", "renamed-employee", "displayName", "新姓名"), 403);
        json("PATCH", employeePath, admin, Map.of("username", "chat-admin", "displayName", "新姓名"), 409);
        JsonNode edited = json("PATCH", employeePath, admin,
                Map.of("username", "renamed-employee", "displayName", "新姓名"), 200);
        assertEquals(employeeId, edited.path("id").asText());
        assertEquals("新姓名", edited.path("displayName").asText());
        json("POST", "/session", null, Map.of("username", "chat-employee", "password", "employee-password"), 401);
        String renamed = login("renamed-employee", "employee-password");
        json("GET", "/chat/conversations/" + kept + "/messages", renamed, null, 200);
        checksImageTurns(admin, renamed, login("renamed-employee", "employee-password"));
        json("DELETE", employeePath, renamed, null, 403);
        json("DELETE", employeePath, admin, null, 204);
        json("GET", employeePath, admin, null, 404);
        json("GET", "/chat/conversations", secondDevice, null, 401);
        json("GET", "/chat/conversations", renamed, null, 401);
        json("POST", "/employees", admin, Map.of("username", "renamed-employee",
                "displayName", "另一人", "password", "other-password"), 409);
        assertFalse(json("GET", "/employees", admin, null, 200).toString().contains(employeeId));
        assertEquals(1, database.queryForObject("SELECT COUNT(*) FROM chat_conversations WHERE id = ?", Integer.class, kept));
    }

    private void verifyTextBranches(String device, String messages, String original, String followUp, String stopped)
            throws Exception {
        String edited = json("POST", messages, device,
                Map.of("clientRequestId", "edit-question", "text", "新的提问", "editMessageId", original), 202)
                .path("messageId").asText();
        awaitReply(messages, device, "SUCCEEDED");
        JsonNode branch = json("GET", messages, device, null, 200).path("items");
        assertEquals(1, branch.size());
        assertEquals(edited, branch.path(0).path("id").asText());
        assertEquals(2, branch.path(0).path("messageVersions").size());
        assertEquals(2, branch.path(0).path("attachments").size());

        json("PUT", "/chat/messages/" + original + "/selection", device, Map.of(), 204);
        branch = json("GET", messages, device, null, 200).path("items");
        assertEquals(2, branch.size());
        assertEquals(followUp, branch.path(0).path("id").asText());
        assertTrue(branch.path(0).path("replies").path(0).path("canContinue").asBoolean());
        Map<String, String> body = Map.of("clientRequestId", "continue-stopped");
        String continued = json("POST", stopped + "/continue", device, body, 202).path("replyId").asText();
        JsonNode generated = awaitReply(messages, device, "SUCCEEDED");
        assertEquals("保留这段 继续回答。", generated.path("text").asText());
        assertEquals(continued, json("POST", stopped + "/continue", device, body, 202).path("replyId").asText());
        json("POST", "/chat/messages/" + followUp + "/replies", device, body, 409);

        json("PUT", "/chat/messages/" + edited + "/selection", device, Map.of(), 204);
        assertEquals(edited, json("GET", messages, device, null, 200).path("items").path(0).path("id").asText());
    }

    private void checksImageTurns(String admin, String firstDevice, String secondDevice) throws Exception {
        String chat = json("POST", "/chat/conversations", firstDevice, Map.of(), 201).path("id").asText();
        String path = "/chat/conversations/" + chat;
        String context = path + "/image-context";
        assertEquals("chat", json("GET", context, firstDevice, null, 200).path("mode").asText());
        json("PUT", path + "/image-mode", firstDevice, Map.of("mode", "image"), 204);
        assertEquals("image", json("GET", context, secondDevice, null, 200).path("mode").asText());
        json("GET", context, admin, null, 404);

        String asset = upload("/assets", firstDevice, "客厅.png", "image/png", png(), 201).path("id").asText();
        Map<String, ?> initial = Map.of("clientRequestId", "image-one", "text", "给客厅照片换灰色布帘",
                "assetIds", List.of(asset), "ratio", "4:3", "resolution", "1K");
        String first = json("POST", path + "/images", firstDevice, initial, 202).path("jobId").asText();
        assertEquals(first, json("POST", path + "/images", secondDevice, initial, 202).path("jobId").asText());
        json("POST", path + "/images", firstDevice, Map.of("clientRequestId", "image-one", "text", "不同提示词"), 409);
        JsonNode completed = awaitImage(first, secondDevice, "COMPLETED");
        assertEquals("优化后：给客厅照片换灰色布帘", completed.path("rewrittenPrompt").asText());
        assertTrue(completed.path("baseJobId").isNull());
        JsonNode originalInput = LAST_IMAGE.get().path("input").path("messages").path(0).path("content");
        assertEquals(2, originalInput.size());
        assertEquals("1180*885", LAST_IMAGE.get().path("parameters").path("size").asText());
        assertEquals(1, IMAGES.get());

        String next = json("POST", path + "/images", secondDevice,
                Map.of("clientRequestId", "image-next", "text", "布帘打开一半"), 202).path("jobId").asText();
        JsonNode nextImage = awaitImage(next, firstDevice, "COMPLETED");
        assertEquals(first, nextImage.path("baseJobId").asText());
        assertTrue(nextImage.path("assetIds").isEmpty());
        assertFalse(originalInput.path(0).equals(LAST_IMAGE.get().path("input").path("messages").path(0).path("content").path(0)));

        String edit = json("POST", path + "/images", secondDevice, Map.of("clientRequestId", "image-edit",
                "text", "给客厅照片换米白色布帘", "editJobId", first), 202).path("jobId").asText();
        JsonNode editImage = awaitImage(edit, firstDevice, "COMPLETED");
        assertEquals(asset, editImage.path("assetIds").path(0).asText());
        assertTrue(editImage.path("baseJobId").isNull());
        assertEquals(originalInput.path(0), LAST_IMAGE.get().path("input").path("messages").path(0).path("content").path(0));
        assertEquals(edit, json("GET", context, secondDevice, null, 200).path("latestJobId").asText());
        JsonNode timeline = json("GET", path + "/messages", secondDevice, null, 200).path("items");
        assertEquals(2, timeline.size());
        assertEquals(next, timeline.path(0).path("image").path("jobId").asText());
        assertEquals(edit, timeline.path(1).path("image").path("jobId").asText());
        assertEquals("给客厅照片换米白色布帘", timeline.path(1).path("text").asText());
        JsonNode versions = timeline.path(1).path("imageVersions");
        assertEquals(2, versions.size());
        assertEquals(edit, versions.path(0).path("jobId").asText());
        assertEquals(first, versions.path(1).path("jobId").asText());
        assertEquals("给客厅照片换灰色布帘", versions.path(1).path("prompt").asText());
        assertArrayEquals(png(416, 320),
                exchange(request("/chat/images/" + edit + "/original", secondDevice).GET().build(), 200).body());
        String thirdVersion = json("POST", path + "/images", firstDevice, Map.of("clientRequestId", "image-edit-again",
                "text", "给客厅照片换浅蓝色布帘", "editJobId", edit), 202).path("jobId").asText();
        awaitImage(thirdVersion, secondDevice, "COMPLETED");
        JsonNode latestPage = json("GET", path + "/messages?limit=1", secondDevice, null, 200);
        assertEquals(next, latestPage.path("items").path(0).path("image").path("jobId").asText());
        JsonNode earlier = json("GET", path + "/messages?before=" + latestPage.path("nextCursor").asText(),
                secondDevice, null, 200).path("items").path(0);
        assertEquals(thirdVersion, earlier.path("image").path("jobId").asText());
        assertEquals(3, earlier.path("imageVersions").size());
        json("GET", "/chat/images/" + edit + "/thumbnail", admin, null, 404);
        json("GET", "/jobs/" + edit, firstDevice, null, 404);
        assertTrue(json("GET", "/jobs", firstDevice, null, 200).isEmpty());

        String newChat = json("POST", "/chat/conversations", firstDevice, Map.of(), 201).path("id").asText();
        String newPath = "/chat/conversations/" + newChat;
        JsonNode empty = json("GET", newPath + "/image-context", secondDevice, null, 200);
        assertEquals("chat", empty.path("mode").asText());
        assertTrue(empty.path("latestJobId").isNull());
        json("POST", newPath + "/images", firstDevice, Map.of("clientRequestId", "other-image",
                "text", "修改上一张图", "baseJobId", edit), 404);
        String pure = json("POST", newPath + "/images", firstDevice, Map.of("clientRequestId", "pure-image",
                "text", "画一张蓝色窗帘"), 202).path("jobId").asText();
        awaitImage(pure, secondDevice, "COMPLETED");
        JsonNode pureInput = LAST_IMAGE.get().path("input").path("messages").path(0).path("content");
        assertEquals(1, pureInput.size());
        assertEquals("优化后：画一张蓝色窗帘", pureInput.path(0).path("text").asText());

        String failed = json("POST", newPath + "/images", firstDevice, Map.of("clientRequestId", "failed-image",
                "text", "模拟改写失败"), 202).path("jobId").asText();
        assertEquals("提示词优化失败，请重试", awaitImage(failed, firstDevice, "FAILED").path("error").asText());
        assertEquals(5, IMAGES.get());
        json("PUT", newPath + "/image-mode", secondDevice, Map.of("mode", "chat"), 204);
        assertEquals("chat", json("GET", newPath + "/image-context", firstDevice, null, 200).path("mode").asText());
        json("POST", newPath + "/messages", secondDevice, Map.of("clientRequestId", "text-after-images",
                "text", "接下来聊窗帘搭配"), 202);
        awaitReply(newPath + "/messages", firstDevice, "SUCCEEDED");
        assertEquals(1, LAST_CHAT.get().path("messages").size());
        assertEquals("接下来聊窗帘搭配", LAST_CHAT.get().path("messages").path(0).path("content").asText());
        json("DELETE", path, firstDevice, null, 204);
        json("GET", "/chat/images/" + edit + "/preview", firstDevice, null, 404);
    }

    private JsonNode awaitImage(String id, String cookie, String status) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        JsonNode image;
        do {
            image = json("GET", "/chat/images/" + id, cookie, null, 200);
            if (status.equals(image.path("status").asText())) return image;
            if ("FAILED".equals(image.path("status").asText())) break;
            Thread.sleep(250);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("图片任务未达到状态 " + status + "，实际为 " + image);
    }

    private JsonNode awaitReply(String path, String token, String status, String... text) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        JsonNode reply;
        do {
            JsonNode row = json("GET", path, token, null, 200).path("items").path(0);
            JsonNode versions = row.path("replies");
            reply = versions.path(versions.size() - 1);
            if (status.equals(reply.path("status").asText())
                    && (text.length == 0 || text[0].equals(reply.path("text").asText()))) return reply;
            if ("FAILED".equals(reply.path("status").asText())) break;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("对话回复未达到状态 " + status + "，实际为 " + reply);
    }

    private String login(String username, String password) throws Exception {
        var response = exchange(request("/session", null).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(
                        Map.of("username", username, "password", password)))).build(), 200);
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }

    private JsonNode upload(String path, String token, String filename, String type, byte[] bytes, int expected)
            throws Exception {
        var multipart = new ByteArrayOutputStream();
        multipart.writeBytes(("--chat-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + filename + "\"\r\nContent-Type: " + type + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        multipart.writeBytes(bytes);
        multipart.writeBytes("\r\n--chat-boundary--\r\n".getBytes(StandardCharsets.UTF_8));
        return JSON.readTree(exchange(request(path, token).header("Content-Type", "multipart/form-data; boundary=chat-boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.toByteArray())).build(), expected).body());
    }

    private JsonNode json(String method, String path, String token, Map<String, ?> body, int expected) throws Exception {
        var request = request(path, token);
        if (body != null) request.header("Content-Type", "application/json");
        byte[] response = exchange(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build(), expected).body();
        return response.length == 0 ? JSON.nullNode() : JSON.readTree(response);
    }

    private HttpRequest.Builder request(String path, String token) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(12));
        if (token != null) request.header("Cookie", token);
        return request;
    }

    private HttpResponse<byte[]> exchange(HttpRequest request, int expected) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(expected, response.statusCode(), () -> request.uri() + " "
                + new String(response.body(), StandardCharsets.UTF_8));
        return response;
    }

    private static HttpServer provider() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/files", exchange -> {
                if (exchange.getRequestMethod().equals("DELETE")) {
                    answer(exchange, Map.of("deleted", true));
                    return;
                }
                LAST_UPLOAD.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                answer(exchange, Map.of("id", "file-test-" + UPLOADS.incrementAndGet()));
            });
            server.createContext("/v1/tools/asr", exchange -> answer(exchange, Map.of("text", "窗纱用暖白色")));
            server.createContext("/v1/tools/tts", exchange -> {
                JsonNode request = JSON.readTree(exchange.getRequestBody());
                assertEquals("pcm", request.path("format").asText());
                try (exchange) {
                    exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                    exchange.sendResponseHeaders(200, 4);
                    exchange.getResponseBody().write(new byte[]{1, 0, 2, 0});
                }
            });
            server.createContext("/chat/completions", ChatIntegrationTests::stream);
            server.createContext("/beta/chat/completions", exchange -> {
                JsonNode request = JSON.readTree(exchange.getRequestBody());
                JsonNode messages = request.path("messages");
                assertEquals("保留这段", messages.path(messages.size() - 1).path("content").asText());
                assertTrue(messages.path(messages.size() - 1).path("prefix").asBoolean());
                try (exchange) {
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write(event(Map.of("content", " 继续回答。"), "stop"));
                    exchange.getResponseBody().write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                }
            });
            server.createContext("/api/v1/services/aigc/multimodal-generation/generation", exchange -> {
                LAST_IMAGE.set(JSON.readTree(exchange.getRequestBody()));
                IMAGES.incrementAndGet();
                String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/test-image.png";
                answer(exchange, Map.of("output", Map.of("choices",
                        List.of(Map.of("message", Map.of("content", List.of(Map.of("image", url))))))));
            });
            server.createContext("/test-image.png", exchange -> {
                byte[] data = png(416, 320);
                try (exchange) {
                    exchange.sendResponseHeaders(200, data.length);
                    exchange.getResponseBody().write(data);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动模拟对话服务", exception);
        }
    }

    private static void stream(HttpExchange exchange) throws IOException {
        JsonNode request = JSON.readTree(exchange.getRequestBody());
        if (!request.path("stream").asBoolean()) {
            String text = JSON.readTree(request.path("messages").path(1).path("content").asText()).path("用户要求").asText();
            String content = "模拟改写失败".equals(text) ? "{}" : JSON.writeValueAsString(Map.of("prompt", "优化后：" + text));
            answer(exchange, Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", content)))));
            return;
        }
        int completion = COMPLETIONS.incrementAndGet();
        boolean thinking = "enabled".equals(request.path("thinking").path("type").asText());
        AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
        BETA_HEADER.set(exchange.getRequestHeaders().getFirst("anthropic-beta"));
        LAST_CHAT.set(request);
        boolean stopped = request.toString().contains("测试停止");
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (var response = exchange.getResponseBody()) {
            if (thinking) {
                response.write(event(Map.of("reasoning_content", "先搜索参考资料"), null));
                response.flush();
                if (completion == 1) RELEASE_THINKING.await(8, TimeUnit.SECONDS);
                String page = "https://example.com/curtains";
                response.write(toolEvent(Map.of("type", "step_reasoning_done", "step", 0)));
                response.write(toolEvent(Map.of("type", "call_started", "step", 0, "call",
                        Map.of("id", "search-test", "index", 0, "type", "deepseek_web_search",
                                "action", Map.of("type", "search", "queries", List.of("窗帘样式"))))));
                response.write(toolEvent(Map.of("type", "call_completed", "step", 0, "call",
                        Map.of("id", "search-test", "index", 0, "status", "completed",
                                "sources", List.of(Map.of("url", page, "title", "窗帘搭配",
                                        "site_name", "家居案例", "site_icon", "https://example.com/icon.png"))))));
                response.write(toolEvent(Map.of("type", "call_started", "step", 0, "call",
                        Map.of("id", "browse-test", "index", 1, "type", "deepseek_web_search",
                                "action", Map.of("type", "open_page", "url", page)))));
                response.write(toolEvent(Map.of("type", "call_completed", "step", 0, "call",
                        Map.of("id", "browse-test", "index", 1, "status", "completed",
                                "page", Map.of("url", page, "title", "窗帘搭配")))));
                response.write(event(Map.of("reasoning_content", "需要选择透光材质"), null));
            }
            response.write(event(Map.of("content", stopped ? "保留这段" : "可以选"), null));
            response.flush();
            if (stopped) RELEASE_STOP.await(10, TimeUnit.SECONDS);
            var citation = Map.of("type", "url_citation", "url_citation",
                    Map.of("url", "https://example.com/curtains", "title", "窗帘搭配", "start_index", 0, "end_index", 7));
            response.write(event(Map.of("content", "暖白纱。", "annotations", List.of(citation),
                    "server_tool_calls", List.of(Map.of("id", "search-result"))), "stop"));
            response.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            exchange.close();
        }
    }

    private static byte[] event(Map<String, ?> delta, String finish) {
        return ("data: " + JSON.writeValueAsString(Map.of("choices", List.of(finish == null
                ? Map.of("delta", delta) : Map.of("delta", delta, "finish_reason", finish)))) + "\n\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] toolEvent(Map<String, ?> tool) {
        return ("data: " + JSON.writeValueAsString(Map.of("choices",
                List.of(Map.of("delta", Map.of(), "server_tool_event", tool)))) + "\n\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void answer(HttpExchange exchange, Map<String, ?> value) throws IOException {
        byte[] data = JSON.writeValueAsBytes(value);
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    private static byte[] png() throws IOException {
        return png(500, 250);
    }

    private static byte[] png(int width, int height) throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }

    private static byte[] wav() {
        return ByteBuffer.allocate(44 + 320).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + 320)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(16_000).putInt(32_000).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(320).array();
    }
}
