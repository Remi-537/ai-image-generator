package com.kk.aiimagegeneratorbackend.service.impl;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import com.kk.aiimagegeneratorbackend.chat.ChatFailure;
import com.kk.aiimagegeneratorbackend.chat.DeepSeekChatClient;
import com.kk.aiimagegeneratorbackend.image.ImageFiles;
import com.kk.aiimagegeneratorbackend.image.ImageFiles.ImageFile;
import com.kk.aiimagegeneratorbackend.image.ImageFiles.Size;
import com.kk.aiimagegeneratorbackend.image.ImageProvider;
import com.kk.aiimagegeneratorbackend.mapper.ChatImageMapper;
import com.kk.aiimagegeneratorbackend.mapper.ImageJobMapper;
import com.kk.aiimagegeneratorbackend.model.ImageJob;
import com.kk.aiimagegeneratorbackend.model.ImageJob.Region;
import com.kk.aiimagegeneratorbackend.model.ImageJob.Request;
import com.kk.aiimagegeneratorbackend.model.ImageJob.View;
import com.kk.aiimagegeneratorbackend.service.ImageJobService;

@Slf4j
@Service
@ConditionalOnWebApplication
@DependsOnDatabaseInitialization
public class ImageJobServiceImpl implements ImageJobService {

    private static final int WORKERS = 3;
    private static final String MODEL = "qwen";
    private static final long RETRY_INTERVAL = 30_000;
    private static final long MAX_AGE = Duration.ofHours(23).toMillis();
    private static final Set<String> RATIOS = Set.of("original", "original-h", "original-v", "1:1", "4:3", "3:4", "16:9", "9:16");
    private static final Set<String> RESOLUTIONS = Set.of("1K", "2K", "standard", "high");

    private final ImageJobMapper mapper;
    private final ChatImageMapper chatImages;
    private final ImageFiles files;
    private final ImageProvider provider;
    private final DeepSeekChatClient deepSeek;
    private final ObjectMapper json;
    private final ExecutorService workers = Executors.newFixedThreadPool(WORKERS);
    private final Set<String> working = ConcurrentHashMap.newKeySet();
    private volatile boolean ready;

    public ImageJobServiceImpl(ImageJobMapper mapper, ChatImageMapper chatImages, ImageFiles files,
                               ImageProvider provider, DeepSeekChatClient deepSeek, ObjectMapper json) {
        this.mapper = mapper;
        this.chatImages = chatImages;
        this.files = files;
        this.provider = provider;
        this.deepSeek = deepSeek;
        this.json = json;
    }

    @PostConstruct
    void migrateImageJobs() {
        try {
            mapper.checkResolutionColumn();
        } catch (BadSqlGrammarException exception) {
            if (!"42S22".equals(exception.getSQLException().getSQLState())) {
                throw exception;
            }
            mapper.addResolutionColumn();
        }
        if ("NO".equals(mapper.sceneNullable())) {
            mapper.allowEmptyScene();
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        // 未提交和已取得图片地址的任务可继续处理，已送出的请求不自动重发。
        mapper.interruptSubmissions("上次生成未完成且无法继续追踪，请使用千问重试");
        ready = true;
    }

    @Scheduled(fixedDelay = 1500)
    public void processQueue() {
        if (!ready || working.size() >= WORKERS) {
            return;
        }
        for (ImageJob job : mapper.due(now())) {
            if (working.size() == WORKERS) {
                break;
            }
            if (working.add(job.id())) {
                workers.execute(() -> {
                    try {
                        process(job);
                    } finally {
                        working.remove(job.id());
                    }
                });
            }
        }
    }

    @PreDestroy
    public void stop() {
        ready = false;
        workers.shutdownNow();
    }

    @Override
    public String upload(String employeeId, byte[] photo) throws IOException {
        return files.saveUpload(employeeId, photo);
    }

    @Override
    public ImageFile asset(String employeeId, String id) {
        return files.upload(employeeId, id);
    }

    @Override
    public View create(String employeeId, Request request) {
        requireProvider();
        String parentId = request.parentId();
        ImageJob parent = parentId == null ? null : find(employeeId, parentId);
        String sceneId = request.sceneId();
        if (parent != null) {
            if (!parent.status().equals("COMPLETED")) {
                throw bad("原方案尚未生成完成");
            }
            sceneId = parent.sceneId();
        }
        if (sceneId == null) {
            throw bad("请先上传含窗户的现场照片");
        }
        files.upload(employeeId, sceneId);
        if (request.fabricId() != null) {
            files.upload(employeeId, request.fabricId());
        }
        if (request.sheerId() != null) {
            files.upload(employeeId, request.sheerId());
        }
        String ratio = request.ratio() == null ? "original" : request.ratio();
        if (!RATIOS.contains(ratio)) {
            throw bad("所选画幅不受支持");
        }
        String resolution = request.resolution();
        if (resolution == null) {
            resolution = parent == null ? "1K" : parent.resolution();
        }
        if (!RESOLUTIONS.contains(resolution)) {
            throw bad("所选分辨率不受支持");
        }
        String prompt = request.prompt() == null ? "" : request.prompt().strip();
        if (prompt.length() > 600) {
            throw bad("效果要求不能超过 600 个字符");
        }
        Region region = request.region();
        if (region != null && !region.valid()) {
            throw bad("请重新框选目标窗户");
        }
        String preference = request.model();
        if (preference != null && !MODEL.equals(preference) && !"auto".equals(preference)) {
            throw bad("当前仅支持千问模型，请更新应用或重新选择模型");
        }
        long now = now();
        ImageJob job = new ImageJob(UUID.randomUUID().toString(), employeeId, parentId, sceneId, request.fabricId(),
                request.sheerId(), MODEL, ratio, resolution, prompt,
                region == null ? null : json.writeValueAsString(region),
                "QUEUED", null, null, now, now);
        mapper.insert(job);
        return view(job);
    }

    @Override
    public void queueChatImage(String employeeId, String jobId, String baseId, String ratio, String resolution, String prompt) {
        requireProvider();
        deepSeek.requireAvailable();
        if (!RATIOS.contains(ratio)) throw bad("所选画幅不受支持");
        if (!Set.of("1K", "2K").contains(resolution)) throw bad("所选分辨率不受支持");
        long time = now();
        mapper.insert(new ImageJob(jobId, employeeId, baseId, null, null, null, MODEL, ratio, resolution,
                prompt, null, "QUEUED", null, null, time, time));
    }

    private void requireProvider() {
        if (!provider.configured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "服务端尚未配置图片生成服务");
        }
    }

    @Override
    public List<View> history(String employeeId, String before) {
        ImageJob cursor = before == null ? null : find(employeeId, before);
        return mapper.history(employeeId, cursor == null ? null : cursor.createdAt(), before)
                .stream().map(this::view).toList();
    }

    @Override
    public View detail(String employeeId, String id) {
        return view(find(employeeId, id));
    }

    @Override
    public ImageFile result(String employeeId, String id, String variant) {
        if (!find(employeeId, id).status().equals("COMPLETED")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "效果图尚未生成");
        }
        return files.result(employeeId, id, variant);
    }

    private void process(ImageJob job) {
        try {
            if (now() - job.createdAt() > MAX_AGE) {
                mapper.fail(job.id(), "生成任务已超时，请重新提交");
                log.warn("图片任务 {} 已超时", job.id());
                return;
            }
            switch (job.status()) {
                case "QUEUED" -> submit(job);
                case "SAVING" -> save(job);
                default -> throw new IllegalStateException("生成任务状态无效");
            }
        } catch (ImageProvider.Refused exception) {
            mapper.fail(job.id(), exception.getMessage());
            log.warn("图片任务 {} 使用 {} 生成失败，原因：{}", job.id(), job.model(), exception.getMessage());
        } catch (IOException | RuntimeException exception) {
            log.warn("处理图片任务 {} 失败，异常类型 {}", job.id(), exception.getClass().getSimpleName());
            if (job.status().equals("QUEUED")) {
                mapper.fail(job.id(), "提交生成失败，请检查素材或稍后重试");
            } else {
                mapper.postpone(job.id(), now() + RETRY_INTERVAL);
            }
        }
    }

    private void submit(ImageJob job) throws IOException {
        if (mapper.claim(job.id(), MODEL) == 0) {
            return;
        }
        log.info("提交图片任务 {}，模型 {}", job.id(), MODEL);
        if (job.sceneId() == null) {
            submitChatImage(job);
            return;
        }
        List<ImageFile> images = new ArrayList<>();
        images.add(job.parentId() == null ? files.upload(job.employeeId(), job.sceneId())
                : files.result(job.employeeId(), job.parentId(), "preview"));
        Region region = region(job);
        String prompt = prompt(job, images, region);
        String size = dimensions(job.ratio(), job.resolution(), files.size(images.get(0)));
        mapper.saving(job.id(), provider.generateQwen(images, prompt, size), now());
    }

    private void submitChatImage(ImageJob job) throws IOException {
        var turn = chatImages.job(job.employeeId(), job.id());
        if (turn == null) return;
        List<String> assetIds = json.readValue(turn.assetIds(), new TypeReference<>() {});
        var images = new ArrayList<ImageFile>();
        if (job.parentId() != null) {
            images.add(files.result(job.employeeId(), job.parentId(), "preview"));
        }
        for (String assetId : assetIds) {
            images.add(files.upload(job.employeeId(), assetId));
        }
        String prompt;
        try {
            prompt = deepSeek.rewriteImagePrompt(job.prompt(), job.parentId() != null, assetIds.size());
        } catch (ChatFailure exception) {
            mapper.fail(job.id(), "提示词优化失败，请重试");
            log.warn("对话图片任务 {} 改写失败，错误码 {}", job.id(), exception.code());
            return;
        }
        if (chatImages.rewrite(job.id(), prompt) == 0) return;
        Size original = images.isEmpty() ? new Size(1024, 1024) : files.size(images.get(0));
        String size = dimensions(job.ratio(), job.resolution(), original);
        mapper.saving(job.id(), provider.generateQwen(images, prompt, size), now());
    }

    private void save(ImageJob job) throws IOException {
        if (!files.resultSaved(job.employeeId(), job.id())) {
            files.saveResult(job.employeeId(), job.id(), provider.download(job.resultUrl()));
        }
        mapper.complete(job.id());
        log.info("图片任务 {} 已完成，模型 {}", job.id(), job.model());
    }

    private String prompt(ImageJob job, List<ImageFile> images, Region region) {
        StringBuilder text = new StringBuilder(job.parentId() == null
                ? "图1是现场照片。在目标窗户安装本次窗帘，若该窗原有窗帘，仅更换该窗的旧帘。\n"
                : "图1是上一版效果图。按本次素材、成品规则及客户要求编辑目标窗户，保留与本次编辑无关的细节。\n");
        text.append("""
                【现场】保留拍摄视角、透视、窗框结构、墙地面、家具和其他窗户。只调整目标窗帘、其必要的遮挡，以及直接受它影响的窗光和阴影。输出一张写实的室内效果图。
                【开合】有布帘且未指定片数和开合时，布帘为左右各一片，两片宽度一致；左右对称打开50%，中央未被布帘遮挡的区域占目标窗户宽度的50%，左右布帘在窗宽范围内各遮挡25%。布帘的片数、开合方式或比例按客户明确指定的内容调整。仅指定开合时仍使用两片；若指定单片，则按客户要求与窗型安排该片的位置和开合。
                【采光】按实际开合程度和素材透光性调整。保留现场的光线方向、时段和室内灯光。敞开的部分保留窗光；半开时按实际遮挡形成明暗过渡；合拢的厚布帘压低该窗的直射光，透光纱帘只柔化入射光。布帘与纱帘叠用时，只在布帘未覆盖处体现纱帘透光。窗附近墙面、地面和家具的受光与阴影随之变化，避免整屋统一提亮或压暗。
                【长度】窗帘底边平直。长帘默认略离地，底边与地面留出窄而可辨的空隙，布料不接触、不堆积在地面。窗台帘等短帘按窗型及客户指定长度处理。只有客户明确要求拖地时才按要求表现拖地。
                【成品】布帘和纱帘保持平整、顺直，呈现细致的织物纹理。不要做抽褶、波浪褶、折痕或皱纹。外层布帘要有扎实的厚度和自然的重量感，不透出窗框、窗外景物或后层轮廓。透光只由纱帘按其参考材质表现。
                【色彩与材质】有参考素材的帘层，以该素材的颜色、织纹、图案、比例和方向为准，随场景光线自然呈色。保持图案连贯，避免拉伸、改色或把材质图当成贴在窗玻璃上的图。无素材时，按客户要求与现场选配；没有指定的颜色、图案和材质根据现场搭配。
                """);
        if (job.fabricId() != null) {
            images.add(files.upload(job.employeeId(), job.fabricId()));
            text.append("图").append(images.size()).append("是朝室内的外层布帘参考。\n");
        }
        if (job.sheerId() != null) {
            images.add(files.upload(job.employeeId(), job.sheerId()));
            text.append("图").append(images.size()).append("是靠窗的透光纱帘参考。\n");
        }
        text.append("【帘层】");
        if (job.sheerId() == null) {
            text.append("只生成单层布帘，不生成纱帘。若图1的目标窗户有旧纱帘，移除该层。\n");
        } else if (job.fabricId() == null) {
            text.append("只生成一层纱帘，不生成布帘。若图1的目标窗户有旧布帘，移除该层。\n");
        } else {
            text.append("必须同时生成布帘和纱帘。布帘朝室内，纱帘靠窗，按开合状态体现两层的遮挡关系。\n");
        }
        if (job.parentId() != null) {
            images.add(files.upload(job.employeeId(), job.sceneId()));
            text.append("图").append(images.size()).append("是原始现场照片，用于核对窗框、房间布局和原有光源。\n");
        }
        if (region != null) {
            text.append(String.format(Locale.ROOT, "目标窗户位于图1左 %.0f%%、上 %.0f%% 至右 %.0f%%、下 %.0f%% 的区域内。%n",
                    region.left() * 100, region.top() * 100, region.right() * 100, region.bottom() * 100));
        }
        if (!job.prompt().isBlank()) {
            text.append("【客户要求】在上述成品规则内执行以下要求。\n").append(job.prompt());
        }
        return text.toString();
    }

    private String dimensions(String ratio, String resolution, Size base) {
        int pixels = switch (resolution) {
            case "1K" -> 1024 * 1024;
            case "2K" -> 2048 * 2048;
            case "high" -> 3_240_000;
            default -> 1_440_000;
        };
        if (!ratio.startsWith("original")) {
            String[] parts = ratio.split(":");
            int widthUnits = Integer.parseInt(parts[0]);
            int heightUnits = Integer.parseInt(parts[1]);
            int factor = (int) Math.sqrt((double) pixels / (widthUnits * heightUnits));
            return (widthUnits * factor) + "*" + (heightUnits * factor);
        }
        double aspect = (double) base.width() / base.height();
        if (ratio.equals("original-h")) {
            aspect = aspect == 1 ? 4.0 / 3 : Math.max(aspect, 1 / aspect);
        } else if (ratio.equals("original-v")) {
            aspect = aspect == 1 ? 3.0 / 4 : Math.min(aspect, 1 / aspect);
        }
        aspect = Math.max(0.125, Math.min(8, aspect));
        int width = (int) Math.floor(Math.sqrt(pixels * aspect));
        int height = (int) Math.floor(Math.sqrt(pixels / aspect));
        if (width > height * 8) {
            width = height * 8;
        }
        if (height > width * 8) {
            height = width * 8;
        }
        return width + "*" + height;
    }

    private ImageJob find(String employeeId, String id) {
        ImageJob job = mapper.find(employeeId, id);
        if (job == null || job.sceneId() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "方案不存在");
        }
        return job;
    }

    private View view(ImageJob job) {
        return new View(job.id(), job.parentId(), job.sceneId(), job.fabricId(), job.sheerId(), job.model(), job.ratio(),
                job.resolution(), job.prompt(), region(job), job.status(), job.error(), job.createdAt());
    }

    private Region region(ImageJob job) {
        return job.region() == null ? null : json.readValue(job.region(), Region.class);
    }

    private long now() {
        return System.currentTimeMillis();
    }

    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
