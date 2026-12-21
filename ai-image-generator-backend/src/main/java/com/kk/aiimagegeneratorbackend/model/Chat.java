package com.kk.aiimagegeneratorbackend.model;

import java.nio.file.Path;
import java.util.List;

public final class Chat {

    private Chat() {
    }

    public record Conversation(String id, String employeeId, String title, long createdAt, long updatedAt,
                               Status latestStatus) {
    }

    public record Message(String id, String conversationId, String employeeId, long sequence, String text,
                          String activeReplyId, long createdAt) {
    }

    public record Reply(String id, String messageId, String conversationId, String employeeId, int version,
                        String clientRequestId, boolean thinking, boolean search, Status status, String answer,
                        String providerBlocks, String errorCode, long revision, long createdAt, long updatedAt) {
    }

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED, STOPPED, INTERRUPTED;

        public boolean active() {
            return this == QUEUED || this == RUNNING;
        }
    }

    public record Attachment(String id, String employeeId, String filename, String mediaType, long size,
                             boolean thumbnail, String providerFileId, Long providerExpiresAt, long createdAt) {
    }

    public record Title(String title) {
    }

    public record Send(String clientRequestId, String text, List<String> attachmentIds, Boolean thinking, Boolean search,
                       String editMessageId) {
    }

    public record Retry(String clientRequestId, Boolean thinking, Boolean search) {
    }

    public record Continue(String clientRequestId) {
    }

    public record Selection(String replyId) {
    }

    public record ConversationView(String id, String title, long updatedAt, Status latestStatus) {
    }

    public record Page<T>(List<T> items, String nextCursor) {
    }

    public record MessageView(String id, long sequence, String text, List<AttachmentView> attachments,
                              String activeReplyId, List<ReplyView> replies, long createdAt, ChatImage.View image,
                              List<ChatImage.View> imageVersions, List<MessageChoice> messageVersions) {
    }

    public record MessageChoice(String id, String text) {
    }

    public record ReplyView(String replyId, int version, Status status, String text, List<Source> sources,
                            String errorCode, long revision, boolean thinking, boolean search, boolean reasoningReceived,
                            String reasoning, List<ToolStep> steps, boolean canContinue,
                            Long thinkingMillis, List<ProcessStep> process) {
    }

    public record ToolStep(String type, String name, String query, String url,
                           int group, String action, String status, List<Source> results) {
    }

    public record ProcessStep(String kind, String state, String text, List<Source> sources) {
    }

    public record Source(String url, String title, int startIndex, int endIndex,
                         String siteName, String icon, String snippet) {
    }

    public record Submitted(String messageId, String replyId, Status status) {
    }

    public record AttachmentView(String attachmentId, String filename, String mediaType, long size, String status,
                                 String thumbnailUrl, String downloadUrl) {
    }

    public record Content(Path path, String mediaType, String filename) {
    }
}
