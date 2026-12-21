package com.kk.aiimagegeneratorbackend.service.impl;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import com.kk.aiimagegeneratorbackend.chat.ChatFailure;
import com.kk.aiimagegeneratorbackend.chat.ChatTimeline;
import com.kk.aiimagegeneratorbackend.image.ImageFiles;
import com.kk.aiimagegeneratorbackend.image.ImageFiles.ImageFile;
import com.kk.aiimagegeneratorbackend.mapper.ChatImageMapper;
import com.kk.aiimagegeneratorbackend.mapper.ChatMapper;
import com.kk.aiimagegeneratorbackend.mapper.ImageJobMapper;
import com.kk.aiimagegeneratorbackend.model.Chat.Conversation;
import com.kk.aiimagegeneratorbackend.model.Chat.Message;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Context;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Request;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Stored;
import com.kk.aiimagegeneratorbackend.model.ChatImage.View;
import com.kk.aiimagegeneratorbackend.model.ImageJob;
import com.kk.aiimagegeneratorbackend.service.ChatImageService;
import com.kk.aiimagegeneratorbackend.service.ImageJobService;

@Service
@ConditionalOnWebApplication
public class ChatImageServiceImpl implements ChatImageService {

    private final ChatMapper chats;
    private final ChatImageMapper turns;
    private final ImageJobMapper jobs;
    private final ImageJobService queue;
    private final ImageFiles files;
    private final ObjectMapper json;
    private final ChatTimeline timeline;

    public ChatImageServiceImpl(ChatMapper chats, ChatImageMapper turns, ImageJobMapper jobs,
                                ImageJobService queue, ImageFiles files, ObjectMapper json, ChatTimeline timeline) {
        this.chats = chats;
        this.turns = turns;
        this.jobs = jobs;
        this.queue = queue;
        this.files = files;
        this.json = json;
        this.timeline = timeline;
    }

    @Override
    public Context context(String employeeId, String conversationId) {
        conversation(employeeId, conversationId);
        return new Context(Objects.requireNonNullElse(turns.mode(conversationId), "chat"),
                turns.latest(employeeId, conversationId), turns.active(employeeId, conversationId) > 0);
    }

    @Override
    @Transactional
    public void saveMode(String employeeId, String conversationId, String mode) {
        if (!"chat".equals(mode) && !"image".equals(mode)) throw bad("请选择对话或图片生成");
        lock(employeeId);
        conversation(employeeId, conversationId);
        turns.saveMode(conversationId, mode);
    }

    @Override
    @Transactional
    public View send(String employeeId, String conversationId, Request request) {
        Request input = normalized(request);
        String requestJson = json.writeValueAsString(input);
        lock(employeeId);
        Conversation conversation = conversation(employeeId, conversationId);
        Stored existing = turns.submitted(employeeId, input.clientRequestId());
        if (existing != null) {
            if (!conversationId.equals(existing.conversationId()) || !requestJson.equals(existing.requestJson())) {
                throw new ChatFailure(HttpStatus.CONFLICT, "REQUEST_CONFLICT", "客户端请求编号已用于不同的请求");
            }
            return view(existing);
        }
        if (turns.active(employeeId, conversationId) > 0) {
            throw new ChatFailure(HttpStatus.CONFLICT, "IMAGE_BUSY", "请等待当前图片生成完成");
        }

        List<String> assets = input.assetIds();
        String base = input.baseJobId();
        String root = null;
        if (input.editJobId() != null) {
            Stored edited = inConversation(employeeId, conversationId, input.editJobId());
            ImageJob previous = jobs.find(employeeId, edited.jobId());
            assets = assetIds(edited);
            base = previous.parentId();
            root = Objects.requireNonNullElse(turns.rootMessage(edited.messageId()), edited.messageId());
        } else if (base == null && assets.isEmpty()) {
            base = turns.latest(employeeId, conversationId);
        }
        if (base != null) {
            inConversation(employeeId, conversationId, base);
            if (!"COMPLETED".equals(jobs.find(employeeId, base).status())) {
                throw bad("请选择已生成完成的图片");
            }
        }
        for (String assetId : assets) files.upload(employeeId, assetId);

        String jobId = UUID.randomUUID().toString();
        String messageId = UUID.randomUUID().toString();
        queue.queueChatImage(employeeId, jobId, base, input.ratio(), input.resolution(), input.text());
        long time = Math.max(System.currentTimeMillis(), conversation.updatedAt() + 1);
        long sequence = chats.lastSequence(conversationId) + 1;
        ChatTimeline.Tree tree = root == null ? timeline.load(employeeId, conversationId) : null;
        Message message = new Message(messageId, conversationId, employeeId, sequence, input.text(), null, time);
        chats.insertMessage(message);
        Stored turn = new Stored(messageId, jobId, employeeId, conversationId, input.clientRequestId(),
                requestJson, json.writeValueAsString(assets), null);
        turns.insert(turn);
        if (root != null) turns.insertRevision(messageId, root);
        else timeline.append(tree, message, null);
        turns.saveMode(conversationId, "image");
        if (sequence == 1 && "新对话".equals(conversation.title())) {
            String title = input.text().replaceAll("\\s+", " ");
            int end = title.offsetByCodePoints(0, Math.min(28, title.codePointCount(0, title.length())));
            chats.rename(employeeId, conversationId, title.substring(0, end), time);
        } else {
            chats.touch(employeeId, conversationId, time);
        }
        return view(turn);
    }

    @Override
    public List<View> versions(String employeeId, String messageId) {
        return turns.versions(employeeId, messageId).stream().map(this::view).toList();
    }

    @Override
    public View detail(String employeeId, String jobId) {
        Stored turn = turns.job(employeeId, jobId);
        if (turn == null) throw missing();
        return view(turn);
    }

    @Override
    public ImageFile result(String employeeId, String jobId, String variant) {
        if (turns.job(employeeId, jobId) == null || !"COMPLETED".equals(jobs.find(employeeId, jobId).status())) {
            throw missing();
        }
        return files.result(employeeId, jobId, variant);
    }

    private Request normalized(Request request) {
        if (request == null || request.clientRequestId() == null
                || !request.clientRequestId().matches("[a-zA-Z0-9_-]{1,80}")) {
            throw bad("客户端请求编号无效");
        }
        String text = request.text() == null ? "" : request.text().strip();
        if (text.isEmpty() || text.length() > 600) throw bad("请输入 1 至 600 个字符的图片要求");
        List<String> assets = request.assetIds() == null ? List.of() : request.assetIds();
        if (assets.size() > 8 || new HashSet<>(assets).size() != assets.size()
                || assets.stream().anyMatch(id -> id == null || id.isBlank())) {
            throw bad("每条消息最多可添加 8 张不同的参考图");
        }
        if (request.editJobId() != null && (request.baseJobId() != null || !assets.isEmpty())) {
            throw bad("编辑旧提示词时使用该消息原有的图片");
        }
        return new Request(request.clientRequestId(), text, assets, request.baseJobId(), request.editJobId(),
                Objects.requireNonNullElse(request.ratio(), "original"), Objects.requireNonNullElse(request.resolution(), "1K"));
    }

    private View view(Stored turn) {
        ImageJob job = jobs.find(turn.employeeId(), turn.jobId());
        String status = job.status();
        if ("SUBMITTING".equals(status)) {
            status = turn.rewrittenPrompt() == null ? "REWRITING" : "GENERATING";
        }
        return new View(job.id(), status, job.prompt(), turn.rewrittenPrompt(), assetIds(turn), job.parentId(),
                job.ratio(), job.resolution(), job.error());
    }

    private List<String> assetIds(Stored turn) {
        return json.readValue(turn.assetIds(), new TypeReference<>() {});
    }

    private Stored inConversation(String employeeId, String conversationId, String jobId) {
        Stored turn = turns.job(employeeId, jobId);
        if (turn == null || !conversationId.equals(turn.conversationId())) throw missing();
        return turn;
    }

    private Conversation conversation(String employeeId, String id) {
        Conversation row = chats.conversation(employeeId, id);
        if (row == null) throw missing();
        return row;
    }

    private void lock(String employeeId) {
        if (chats.lockEmployee(employeeId) == null) {
            throw new ChatFailure(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "请重新登录");
        }
    }

    private ChatFailure bad(String message) {
        return new ChatFailure(HttpStatus.BAD_REQUEST, "INVALID_IMAGE_REQUEST", message);
    }

    private ChatFailure missing() {
        return new ChatFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "对话或图片不存在");
    }
}
