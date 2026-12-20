package com.kk.aiimagegeneratorbackend;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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
import com.kk.aiimagegeneratorbackend.service.impl.ImageJobServiceImpl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:curtain_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "curtain.provider-key=unpaid-test-stub"
})
class AiImageGeneratorBackendApplicationTests {

    private static final JsonMapper JSON = new JsonMapper();
    private static final byte[] PHOTO = photo();
    private static final AtomicReference<JsonNode> QWEN = new AtomicReference<>();
    private static final HttpServer PROVIDER = provider();

    @TempDir
    static Path storage;

    @LocalServerPort
    int port;

    @Autowired
    EmployeeService employees;

    @Autowired
    JdbcTemplate database;

    @Autowired
    ImageJobServiceImpl imageJobs;

    private final HttpClient client = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dynamicProperties(DynamicPropertyRegistry registry) throws IOException {
        // H2 测试库已经由连接地址创建，直接执行建表语句。
        String tables = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8)
                .replaceAll("(?im)^\\h*(?:CREATE DATABASE|USE)\\h+[^;]+;\\h*(?:\\R|$)", "");
        Path testSchema = Files.writeString(storage.resolve("schema-h2.sql"), tables);
        registry.add("spring.sql.init.schema-locations", () -> testSchema.toUri().toString());
        registry.add("curtain.storage", () -> storage.toString());
        registry.add("curtain.provider-url", AiImageGeneratorBackendApplicationTests::providerUrl);
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop(0);
    }

    @Test
    void restoresJobsForTheSameAccountAndKeepsEditsAndPhotosPrivate() throws Exception {
        employees.initializeAdministrator("test-admin", "test-admin-password".toCharArray());
        String admin = login("test-admin", "test-admin-password");
        JsonNode person = json(send("POST", "/employees", admin,
                Map.of("username", "employee", "displayName", "店员", "password", "employee-start"), 201));
        String employee = login("employee", "employee-start");
        assertEquals(2, json(send("GET", "/employees", admin, null, 200)).size());
        send("GET", "/employees", employee, null, 403);

        String scene = upload(employee);
        String fabric = upload(employee);
        String sheer = upload(employee);
        send("GET", "/assets/" + scene, admin, null, 404);
        send("POST", "/jobs", employee, Map.of("sceneId", scene, "resolution", "unknown"), 400);
        send("POST", "/jobs", employee, Map.of("sceneId", scene, "model", "wan"), 400);
        JsonNode job = json(send("POST", "/jobs", employee, Map.of(
                "sceneId", scene, "fabricId", fabric, "sheerId", sheer, "model", "auto",
                "ratio", "4:3", "prompt", "两层窗帘",
                "region", Map.of("left", 0.1, "top", 0.2, "right", 0.8, "bottom", 0.9)), 202));
        String id = job.path("id").asText();
        String deletedCookie = send("POST", "/session/logout", employee, Map.of(), 204)
                .headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(deletedCookie.startsWith("satoken="));
        assertTrue(deletedCookie.contains("Max-Age=0"));
        send("GET", "/jobs/" + id, employee, null, 401);

        String otherDevice = login("employee", "employee-start");
        JsonNode completed = awaitJob(otherDevice, id);
        assertEquals(id, json(send("GET", "/jobs", otherDevice, null, 200)).get(0).path("id").asText());
        assertEquals("qwen", completed.path("model").asText());
        assertEquals("1K", completed.path("resolution").asText());
        assertEquals("qwen-image-2.1-pro", QWEN.get().path("model").asText());
        assertEquals("1180*885", QWEN.get().path("parameters").path("size").asText());
        assertFalse(QWEN.get().path("parameters").has("bbox_list"));
        String generationPrompt = promptOf(QWEN.get());
        assertTrue(generationPrompt.contains("半开时按实际遮挡形成明暗过渡"));
        assertTrue(generationPrompt.contains("只有客户明确要求拖地时才按要求表现拖地"));
        assertTrue(generationPrompt.contains("不要做抽褶、波浪褶、折痕或皱纹"));
        assertTrue(generationPrompt.contains("不透出窗框、窗外景物或后层轮廓"));
        assertTrue(generationPrompt.contains("图2是朝室内的外层布帘参考"));
        assertTrue(generationPrompt.contains("图3是靠窗的透光纱帘参考"));
        assertTrue(generationPrompt.contains("必须同时生成布帘和纱帘"));
        assertTrue(generationPrompt.contains("左右对称打开50%"));
        assertTrue(generationPrompt.contains("左右布帘在窗宽范围内各遮挡25%"));
        assertTrue(generationPrompt.contains("目标窗户位于图1左 10%、上 20% 至右 80%、下 90%"));

        // 用已生成的文件模拟旧方案，验证模型退役后仍可读取和继续编辑。
        database.update("UPDATE image_jobs SET model = 'wan' WHERE id = ?", id);
        assertEquals("wan", json(send("GET", "/jobs/" + id, otherDevice, null, 200)).path("model").asText());
        assertEquals(320, ImageIO.read(new ByteArrayInputStream(
                send("GET", "/jobs/" + id + "/images/thumbnail", otherDevice, null, 200).body())).getWidth());
        assertArrayEquals(PHOTO, send("GET", "/jobs/" + id + "/images/original", otherDevice, null, 200).body());
        send("GET", "/jobs/" + id + "/images/thumbnail", admin, null, 404);

        JsonNode edit = json(send("POST", "/jobs", otherDevice, Map.of(
                "parentId", id, "fabricId", fabric, "sheerId", sheer, "model", "qwen", "prompt", "布帘半开，底部拖地",
                "ratio", "9:16", "resolution", "2K"), 202));
        JsonNode version = awaitJob(otherDevice, edit.path("id").asText());
        assertEquals(id, version.path("parentId").asText());
        assertEquals(scene, version.path("sceneId").asText());
        assertEquals("2K", version.path("resolution").asText());
        assertEquals("qwen-image-2.1-pro", QWEN.get().path("model").asText());
        assertEquals("1530*2720", QWEN.get().path("parameters").path("size").asText());
        assertEquals(5, QWEN.get().path("input").path("messages").get(0).path("content").size());
        String editPrompt = promptOf(QWEN.get());
        assertTrue(editPrompt.contains("图1是上一版效果图"));
        assertTrue(editPrompt.contains("图4是原始现场照片"));
        assertTrue(editPrompt.endsWith("布帘半开，底部拖地"));
        JsonNode inherited = json(send("POST", "/jobs", otherDevice, Map.of(
                "parentId", version.path("id").asText(), "model", "qwen", "prompt", "保持布纹",
                "ratio", "original-v"), 202));
        assertEquals("2K", awaitJob(otherDevice, inherited.path("id").asText()).path("resolution").asText());
        assertEquals("1773*2364", QWEN.get().path("parameters").path("size").asText());

        JsonNode withoutMaterials = json(send("POST", "/jobs", otherDevice, Map.of(
                "sceneId", scene, "region", Map.of("left", 0.1, "top", 0.2, "right", 0.8, "bottom", 0.9)), 202));
        JsonNode defaultJob = awaitJob(otherDevice, withoutMaterials.path("id").asText());
        assertEquals("qwen", defaultJob.path("model").asText());
        assertEquals("qwen-image-2.1-pro", QWEN.get().path("model").asText());
        String defaultPrompt = promptOf(QWEN.get());
        assertTrue(defaultPrompt.contains("没有指定的颜色、图案和材质根据现场搭配"));
        assertFalse(defaultPrompt.contains("浅米色"));
        assertTrue(defaultPrompt.contains("目标窗户位于图1左 10%、上 20% 至右 80%、下 90%"));
        assertTrue(defaultPrompt.contains("只生成单层布帘，不生成纱帘"));

        JsonNode onlyFabric = json(send("POST", "/jobs", otherDevice,
                Map.of("sceneId", scene, "fabricId", fabric, "prompt", "左侧单片，全合拢"), 202));
        awaitJob(otherDevice, onlyFabric.path("id").asText());
        String fabricPrompt = promptOf(QWEN.get());
        assertTrue(fabricPrompt.contains("只生成单层布帘，不生成纱帘"));
        assertTrue(fabricPrompt.contains("布帘的片数、开合方式或比例按客户明确指定的内容调整"));
        assertTrue(fabricPrompt.endsWith("左侧单片，全合拢"));

        JsonNode onlySheer = json(send("POST", "/jobs", otherDevice,
                Map.of("parentId", id, "sheerId", sheer), 202));
        awaitJob(otherDevice, onlySheer.path("id").asText());
        String sheerPrompt = promptOf(QWEN.get());
        assertTrue(sheerPrompt.contains("图2是靠窗的透光纱帘参考"));
        assertTrue(sheerPrompt.contains("只生成一层纱帘，不生成布帘"));
        assertFalse(sheerPrompt.contains("是朝室内的外层布帘参考"));

        String personId = person.path("id").asText();
        database.update("""
                INSERT INTO image_jobs (id, employee_id, scene_id, model, ratio, prompt, status, created_at, next_at)
                VALUES ('old-running', ?, ?, 'wan', 'original', '', 'RUNNING', 0, 0)
                """, personId, scene);
        imageJobs.recover();
        JsonNode retired = json(send("GET", "/jobs/old-running", otherDevice, null, 200));
        assertEquals("FAILED", retired.path("status").asText());
        assertTrue(retired.path("error").asText().contains("请使用千问重试"));

        send("POST", "/employees/" + personId + "/password", admin, Map.of("password", "employee-reset"), 204);
        send("GET", "/jobs", otherDevice, null, 401);
        String resetSession = login("employee", "employee-reset");
        assertEquals(7, json(send("GET", "/jobs", resetSession, null, 200)).size());
        send("POST", "/employees/" + personId + "/status", admin, Map.of("active", false), 204);
        send("GET", "/jobs", resetSession, null, 401);
        send("POST", "/session", null, Map.of("username", "employee", "password", "employee-reset"), 401);
    }

    private String login(String username, String password) throws Exception {
        var response = send("POST", "/session", null, Map.of("username", username, "password", password), 200);
        assertFalse(json(response).has("token"));
        assertTrue(json(response).has("employee"));
        assertTrue(response.headers().firstValue("satoken").isEmpty());
        String cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(cookie.startsWith("satoken="));
        assertTrue(cookie.contains("Path=/api"));
        assertTrue(cookie.contains("HttpOnly"));
        assertTrue(cookie.contains("SameSite=Strict"));
        return cookie.split(";", 2)[0];
    }

    private String upload(String token) throws Exception {
        var multipart = new ByteArrayOutputStream();
        multipart.writeBytes(("--curtain\r\nContent-Disposition: form-data; name=\"file\"; filename=\"photo.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        multipart.writeBytes(PHOTO);
        multipart.writeBytes("\r\n--curtain--\r\n".getBytes(StandardCharsets.UTF_8));
        HttpRequest request = request("/assets", token).header("Content-Type", "multipart/form-data; boundary=curtain")
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.toByteArray())).build();
        return json(exchange(request, 201)).path("id").asText();
    }

    private JsonNode awaitJob(String token, String id) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(22).toNanos();
        while (System.nanoTime() < until) {
            JsonNode job = json(send("GET", "/jobs/" + id, token, null, 200));
            String status = job.path("status").asText();
            assertFalse(status.equals("FAILED"), job.toString());
            if (status.equals("COMPLETED")) {
                return job;
            }
            Thread.sleep(250);
        }
        throw new AssertionError("任务未在预计时间内完成");
    }

    private HttpRequest.Builder request(String path, String token) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(5));
        if (token != null) {
            request.header("Cookie", token);
        }
        return request;
    }

    private HttpResponse<byte[]> send(String method, String path, String token, Map<String, ?> body, int expected)
            throws Exception {
        var request = request(path, token);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return exchange(request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
                .build(), expected);
    }

    private HttpResponse<byte[]> exchange(HttpRequest request, int expected) throws Exception {
        HttpResponse<byte[]> response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(expected, response.statusCode(), () -> request.uri() + " " +
                new String(response.body(), StandardCharsets.UTF_8));
        return response;
    }

    private JsonNode json(HttpResponse<byte[]> response) {
        return JSON.readTree(response.body());
    }

    private String promptOf(JsonNode request) {
        JsonNode content = request.path("input").path("messages").get(0).path("content");
        return content.get(content.size() - 1).path("text").asText();
    }

    private static String providerUrl() {
        return "http://127.0.0.1:" + PROVIDER.getAddress().getPort();
    }

    private static HttpServer provider() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/services/aigc/multimodal-generation/generation", exchange -> {
                QWEN.set(JSON.readTree(exchange.getRequestBody()));
                result(exchange);
            });
            server.createContext("/fixture.png", exchange -> reply(exchange, "image/png", PHOTO));
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动模拟模型服务", exception);
        }
    }

    private static void result(HttpExchange exchange) throws IOException {
        Object choices = List.of(Map.of("message", Map.of("content",
                List.of(Map.of("image", providerUrl() + "/fixture.png")))));
        reply(exchange, "application/json", JSON.writeValueAsBytes(
                Map.of("output", Map.of("choices", choices))));
    }

    private static void reply(HttpExchange exchange, String type, byte[] data) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    private static byte[] photo() {
        try (var output = new ByteArrayOutputStream()) {
            ImageIO.write(new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB), "png", output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("无法生成测试图片", exception);
        }
    }
}
