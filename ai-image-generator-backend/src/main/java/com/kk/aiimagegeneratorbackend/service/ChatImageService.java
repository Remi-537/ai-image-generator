package com.kk.aiimagegeneratorbackend.service;

import com.kk.aiimagegeneratorbackend.image.ImageFiles.ImageFile;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Context;
import com.kk.aiimagegeneratorbackend.model.ChatImage.Request;
import com.kk.aiimagegeneratorbackend.model.ChatImage.View;

public interface ChatImageService {

    Context context(String employeeId, String conversationId);

    void saveMode(String employeeId, String conversationId, String mode);

    View send(String employeeId, String conversationId, Request request);

    View message(String employeeId, String messageId);

    View detail(String employeeId, String jobId);

    ImageFile result(String employeeId, String jobId, String variant);
}
