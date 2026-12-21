package com.kk.aiimagegeneratorbackend.model;

import java.util.List;

public final class ChatImage {

    private ChatImage() {
    }

    public record Request(String clientRequestId, String text, List<String> assetIds, String baseJobId,
                          String editJobId, String ratio, String resolution) {
    }

    public record Stored(String messageId, String jobId, String employeeId, String conversationId,
                         String clientRequestId, String requestJson, String assetIds, String rewrittenPrompt) {
    }

    public record View(String jobId, String status, String prompt, String rewrittenPrompt, List<String> assetIds,
                       String baseJobId, String ratio, String resolution, String error) {
    }

    public record Context(String mode, String latestJobId, boolean generating) {
    }

    public record Mode(String mode) {
    }
}
