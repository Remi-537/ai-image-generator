package com.kk.aiimagegeneratorbackend.service;

import java.io.IOException;
import java.util.List;

import com.kk.aiimagegeneratorbackend.image.ImageFiles.ImageFile;
import com.kk.aiimagegeneratorbackend.model.ImageJob.Request;
import com.kk.aiimagegeneratorbackend.model.ImageJob.View;

public interface ImageJobService {

    String upload(String employeeId, byte[] photo) throws IOException;

    ImageFile asset(String employeeId, String id);

    View create(String employeeId, Request request);

    void queueChatImage(String employeeId, String jobId, String baseId, String ratio, String resolution, String prompt);

    List<View> history(String employeeId, String before);

    View detail(String employeeId, String id);

    ImageFile result(String employeeId, String id, String variant);
}
