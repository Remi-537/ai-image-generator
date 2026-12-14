package com.kk.aiimagegeneratorbackend.image;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.kk.aiimagegeneratorbackend.image.ImageFiles.ImageFile;
import com.kk.aiimagegeneratorbackend.image.ImageFiles.Size;
import com.kk.aiimagegeneratorbackend.model.ImageJob.Region;

@Component
public class ImageProvider {

    private static final String SYNC = "/api/v1/services/aigc/multimodal-generation/generation";
    private static final String ASYNC = "/api/v1/services/aigc/image-generation/generation";
    private static final int MAX_RESULT_BYTES = 30 * 1024 * 1024;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper json;
    private final ImageFiles files;
    private final String endpoint;
    private final String key;

    public ImageProvider(ObjectMapper json, ImageFiles files, @Value("${curtain.provider-url}") String endpoint,
                         @Value("${curtain.provider-key}") String key) {
        this.json = json;
        this.files = files;
        this.endpoint = endpoint.replaceAll("/+$", "");
        this.key = key;
    }

    public boolean configured() {
        return !key.isBlank();
    }

    public String submitWan(List<ImageFile> images, Region region, String prompt, String size) throws IOException {
        JsonNode response = send(request(ASYNC).header("X-DashScope-Async", "enable")
                .POST(body("wan2.7-image-pro", images, region, prompt, size, true)).build());
        String task = response.path("output").path("task_id").asText();
        if (!task.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new Refused("万相未返回可查询的任务编号");
        }
        return task;
    }

    public String generateQwen(List<ImageFile> images, String prompt, String size) throws IOException {
        JsonNode response = send(request(SYNC).POST(body("qwen-image-2.1-pro", images, null, prompt, size, false)).build());
        return result(response.path("output"));
    }

    public String queryWan(String id) throws IOException {
        JsonNode output = send(request("/api/v1/tasks/" + id).GET().build()).path("output");
        return switch (output.path("task_status").asText()) {
            case "PENDING", "RUNNING" -> null;
            case "SUCCEEDED" -> result(output);
            case "FAILED", "CANCELED", "UNKNOWN" -> throw new Refused("万相未能完成本次生成");
            default -> throw new IOException("万相任务状态无法识别");
        };
    }

    public byte[] download(String url) throws IOException {
        URI uri = URI.create(url);
        // 下载地址来自服务商，允许百炼结果域名与配置的代理自身。
        String host = uri.getHost();
        boolean providerHost = host != null && host.equalsIgnoreCase(URI.create(endpoint).getHost())
                && uri.getScheme().equalsIgnoreCase(URI.create(endpoint).getScheme());
        boolean resultHost = host != null && "https".equalsIgnoreCase(uri.getScheme())
                && (host.endsWith(".aliyuncs.com") || host.endsWith(".alicdn.com"));
        if (!providerHost && !resultHost) {
            throw new Refused("图片服务返回了无法使用的下载地址");
        }
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).GET().build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("下载图片时任务被中断", exception);
        }
        try (InputStream body = response.body()) {
            if (response.statusCode() == 403 || response.statusCode() == 404) {
                throw new Refused("图片服务的结果文件已失效");
            }
            if (response.statusCode() != 200) {
                throw new IOException("下载生成图片失败");
            }
            byte[] bytes = body.readNBytes(MAX_RESULT_BYTES + 1);
            if (bytes.length > MAX_RESULT_BYTES) {
                throw new Refused("生成图片超出了文件大小限制");
            }
            return bytes;
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofMinutes(4))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json");
    }

    private HttpRequest.BodyPublisher body(String model, List<ImageFile> images, Region region, String prompt,
                                           String size, boolean wan) throws IOException {
        List<Map<String, String>> content = new ArrayList<>();
        for (ImageFile image : images) {
            content.add(Map.of("image", files.inline(image)));
        }
        content.add(Map.of("text", prompt));
        Map<String, Object> parameters = new LinkedHashMap<>(Map.of("size", size, "n", 1, "watermark", false));
        if (!wan) {
            parameters.put("prompt_extend", false);
        }
        if (region != null) {
            Size base = files.size(images.get(0));
            List<List<List<Integer>>> boxes = new ArrayList<>();
            boxes.add(List.of(List.of(
                    (int) Math.floor(region.left() * base.width()), (int) Math.floor(region.top() * base.height()),
                    Math.min(base.width() - 1, (int) Math.ceil(region.right() * base.width())),
                    Math.min(base.height() - 1, (int) Math.ceil(region.bottom() * base.height())))));
            for (int index = 1; index < images.size(); index++) {
                boxes.add(List.of());
            }
            parameters.put("bbox_list", boxes);
        }
        return HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of(
                "model", model, "input", Map.of("messages", List.of(Map.of("role", "user", "content", content))),
                "parameters", parameters)));
    }

    private JsonNode send(HttpRequest request) throws IOException {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429 || response.statusCode() >= 500) {
                throw new IOException("图片服务暂时不可用");
            }
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new Refused("图片服务密钥或模型权限无效");
            }
            if (response.statusCode() >= 400) {
                throw new Refused("图片服务拒绝了本次请求，请检查素材和画幅");
            }
            JsonNode data = json.readTree(response.body());
            if (data.hasNonNull("code")) {
                throw new Refused("图片服务未能处理本次请求");
            }
            return data;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("调用图片服务时任务被中断", exception);
        }
    }

    private String result(JsonNode output) throws IOException {
        for (JsonNode choice : output.path("choices")) {
            for (JsonNode content : choice.path("message").path("content")) {
                if (content.hasNonNull("image")) {
                    return content.path("image").asText();
                }
            }
        }
        for (JsonNode result : output.path("results")) {
            if (result.hasNonNull("url")) {
                return result.path("url").asText();
            }
        }
        throw new Refused("图片服务未返回有效的效果图");
    }

    public static class Refused extends IOException {

        public Refused(String message) {
            super(message);
        }
    }
}
