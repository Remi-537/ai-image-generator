package com.kk.aiimagegeneratorbackend.model;

public record ImageJob(String id, String employeeId, String parentId, String sceneId, String fabricId,
                       String sheerId, String model, String ratio, String resolution, String prompt, String region,
                       String status, String remoteId, String resultUrl, String error, long createdAt, long nextAt) {

    public record Request(String parentId, String sceneId, String fabricId, String sheerId, String model,
                          String ratio, String resolution, String prompt, Region region) {
    }

    public record Region(double left, double top, double right, double bottom) {

        public boolean valid() {
            return left >= 0 && top >= 0 && right <= 1 && bottom <= 1
                    && right - left >= 0.02 && bottom - top >= 0.02;
        }
    }

    public record View(String id, String parentId, String sceneId, String fabricId, String sheerId,
                       String model, String ratio, String resolution, String prompt, Region region,
                       String status, String error, long createdAt) {
    }
}
