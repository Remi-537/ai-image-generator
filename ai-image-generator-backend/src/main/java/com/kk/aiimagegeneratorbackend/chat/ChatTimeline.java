package com.kk.aiimagegeneratorbackend.chat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.kk.aiimagegeneratorbackend.mapper.ChatMapper;
import com.kk.aiimagegeneratorbackend.mapper.ChatTimelineMapper;
import com.kk.aiimagegeneratorbackend.mapper.ChatTimelineMapper.Link;
import com.kk.aiimagegeneratorbackend.model.Chat.Message;
import com.kk.aiimagegeneratorbackend.model.Chat.MessageChoice;

@Component
public class ChatTimeline {

    private final ChatMapper messages;
    private final ChatTimelineMapper timeline;

    public ChatTimeline(ChatMapper messages, ChatTimelineMapper timeline) {
        this.messages = messages;
        this.timeline = timeline;
    }

    public Tree load(String employeeId, String conversationId) {
        List<Message> rows = messages.messages(employeeId, conversationId, null, Integer.MAX_VALUE);
        String active = timeline.active(conversationId);
        Map<String, Link> links = new LinkedHashMap<>();
        if (active == null) {
            // 旧会话按原有顺序建立父子关系，首次写入分支时再落库。
            Message parent = null;
            for (int index = rows.size() - 1; index >= 0; index--) {
                Message row = rows.get(index);
                links.put(row.id(), new Link(row.id(), conversationId, parent == null ? null : parent.id(),
                        parent == null ? null : parent.activeReplyId(), null));
                parent = row;
            }
            return new Tree(rows, links, parent == null ? null : parent.id(), false);
        }
        for (Link link : timeline.links(conversationId)) links.put(link.messageId(), link);
        return new Tree(rows, links, active, true);
    }

    public void append(Tree tree, Message message, String editSource) {
        initialize(tree);
        Link edited = tree.links().get(editSource);
        Message parent = tree.find(tree.active());
        timeline.insert(new Link(message.id(), message.conversationId(),
                edited != null ? edited.parentMessageId() : parent == null ? null : parent.id(),
                edited != null ? edited.parentReplyId() : parent == null ? null : parent.activeReplyId(), editSource));
        timeline.choose(message.conversationId(), message.id());
    }

    public void choose(Tree tree, Message message, String replyId) {
        initialize(tree);
        List<Message> path = tree.path(message.id());
        for (int index = 1; index < path.size(); index++) {
            Message parent = path.get(index);
            String requiredReply = tree.links().get(path.get(index - 1).id()).parentReplyId();
            if (requiredReply != null && !Objects.equals(requiredReply, parent.activeReplyId())) {
                messages.selectReply(parent.employeeId(), parent.id(), requiredReply);
            }
        }
        Message tip = message;
        String selectedReply = replyId;
        while (true) {
            Message next = null;
            for (Message candidate : tree.rows()) {
                Link link = tree.links().get(candidate.id());
                if (link != null && Objects.equals(link.parentMessageId(), tip.id())
                        && Objects.equals(link.parentReplyId(), selectedReply)) {
                    next = candidate;
                    break;
                }
            }
            if (next == null) break;
            tip = next;
            selectedReply = tip.activeReplyId();
        }
        timeline.choose(message.conversationId(), tip.id());
    }

    private void initialize(Tree tree) {
        if (!tree.initialized()) tree.links().values().forEach(timeline::insert);
    }

    public record Tree(List<Message> rows, Map<String, Link> links, String active, boolean initialized) {

        public Message find(String id) {
            return rows.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
        }

        public List<Message> path(String tip) {
            Map<String, Message> byId = new LinkedHashMap<>();
            for (Message row : rows) byId.put(row.id(), row);
            var path = new ArrayList<Message>();
            String id = tip;
            while (id != null) {
                Message row = byId.get(id);
                if (row == null) break;
                path.add(row);
                Link link = links.get(id);
                id = link == null ? null : link.parentMessageId();
            }
            return path;
        }

        public List<MessageChoice> versions(Message row) {
            Link selected = links.get(row.id());
            if (selected == null) return List.of();
            return java.util.stream.IntStream.iterate(rows.size() - 1, index -> index >= 0, index -> index - 1)
                    .mapToObj(rows::get).filter(candidate -> {
                Link link = links.get(candidate.id());
                return candidate.activeReplyId() != null && link != null
                        && Objects.equals(selected.parentMessageId(), link.parentMessageId())
                        && Objects.equals(selected.parentReplyId(), link.parentReplyId());
            }).map(candidate -> new MessageChoice(candidate.id(), candidate.text())).toList();
        }
    }
}
