package com.kk.aiimagegeneratorbackend.chat;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import com.kk.aiimagegeneratorbackend.model.Chat.Attachment;
import com.kk.aiimagegeneratorbackend.model.Chat.Content;

@Slf4j
@Component
public class ChatFiles {

    private static final long MIB = 1024L * 1024;
    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("jpg", "image/jpeg"), Map.entry("jpeg", "image/jpeg"),
            Map.entry("png", "image/png"), Map.entry("gif", "image/gif"),
            Map.entry("pdf", "application/pdf"), Map.entry("doc", "application/msword"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("ppt", "application/vnd.ms-powerpoint"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("txt", "text/plain"), Map.entry("md", "text/markdown"),
            Map.entry("csv", "text/csv"), Map.entry("json", "application/json"));

    private final Path root;

    public ChatFiles(@Value("${curtain.storage}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize().resolve("chat");
    }

    public LocalFile save(String employeeId, MultipartFile file) {
        String name = filename(file.getOriginalFilename());
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String type = TYPES.get(extension);
        if (type == null || !name.contains(".")) {
            throw failure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "FILE_TYPE", "不支持此附件格式");
        }
        boolean image = type.startsWith("image/");
        boolean document = extension.matches("pdf|docx?|pptx?");
        checkSize(file, (image || document ? 64 : 32) * MIB);
        String id = UUID.randomUUID().toString();
        Path directory = directory(employeeId, id);
        Path path = directory.resolve("original");
        try {
            Files.createDirectories(directory);
            file.transferTo(path);
            if (image) thumbnail(path, directory.resolve("thumbnail.jpg"), type);
            return new LocalFile(id, path, name, type, file.getSize(), image,
                    document ? "rich_layout_recognition" : "user_data");
        } catch (IOException | RuntimeException exception) {
            remove(employeeId, id);
            if (exception instanceof ChatFailure failure) throw failure;
            log.warn("保存对话附件失败，附件 {}，类型 {}", id, exception.getClass().getSimpleName());
            throw failure(HttpStatus.INTERNAL_SERVER_ERROR, "ATTACHMENT_IO", "无法保存附件");
        }
    }

    private void thumbnail(Path original, Path small, String type) throws IOException {
        BufferedImage image;
        try (var input = ImageIO.createImageInputStream(original.toFile())) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalidImage();
            var reader = readers.next();
            try {
                if (!type.equals("image/" + reader.getFormatName().toLowerCase(Locale.ROOT))) throw invalidImage();
                reader.setInput(input, true, true);
                int factor = Math.max(1, Math.max(reader.getWidth(0), reader.getHeight(0)) / 320);
                var settings = reader.getDefaultReadParam();
                settings.setSourceSubsampling(factor, factor, 0, 0);
                image = reader.read(0, settings);
            } finally {
                reader.dispose();
            }
        } catch (IOException exception) {
            throw invalidImage();
        }
        double scale = Math.min(1, 320.0 / Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        var resized = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = resized.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image, 0, 0, width, height, Color.WHITE, null);
        } finally {
            graphics.dispose();
        }
        ImageIO.write(resized, "jpg", small.toFile());
    }

    public Content content(Attachment attachment, String variant) {
        Path directory = directory(attachment.employeeId(), attachment.id());
        Content file = switch (variant) {
            case "thumbnail" -> attachment.thumbnail()
                    ? new Content(directory.resolve("thumbnail.jpg"), "image/jpeg", null) : null;
            case "original" -> new Content(directory.resolve("original"), attachment.mediaType(), attachment.filename());
            default -> null;
        };
        if (file == null || !Files.isRegularFile(file.path())) {
            throw failure(HttpStatus.NOT_FOUND, "NOT_FOUND", "附件文件不存在");
        }
        return file;
    }

    public String purpose(String filename) {
        return filename.toLowerCase(Locale.ROOT).matches(".*\\.(pdf|docx?|pptx?)$")
                ? "rich_layout_recognition" : "user_data";
    }

    public String transcribe(MultipartFile file, DeepSeekChatClient provider) {
        checkSize(file, 8 * MIB);
        Path temporary = null;
        try {
            Files.createDirectories(root);
            temporary = Files.createTempFile(root, "asr-", ".wav");
            file.transferTo(temporary);
            var audio = AudioSystem.getAudioFileFormat(temporary.toFile());
            var format = audio.getFormat();
            if (audio.getType() != AudioFileFormat.Type.WAVE || !AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())
                    || format.getChannels() != 1 || format.getSampleSizeInBits() != 16
                    || format.getFrameRate() <= 0 || audio.getFrameLength() <= 0) {
                throw invalidAudio();
            }
            if (audio.getFrameLength() / format.getFrameRate() > 120) {
                throw failure(HttpStatus.PAYLOAD_TOO_LARGE, "AUDIO_DURATION", "录音不能超过 120 秒");
            }
            return provider.transcribe(temporary);
        } catch (UnsupportedAudioFileException exception) {
            throw invalidAudio();
        } catch (IOException exception) {
            log.warn("处理对话录音失败，类型 {}", exception.getClass().getSimpleName());
            throw failure(HttpStatus.INTERNAL_SERVER_ERROR, "AUDIO_IO", "无法读取录音");
        } finally {
            if (temporary != null) delete(temporary);
        }
    }

    public void remove(String employeeId, String id) {
        Path directory = directory(employeeId, id);
        delete(directory.resolve("original"));
        delete(directory.resolve("thumbnail.jpg"));
        delete(directory);
    }

    private void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            log.warn("清理对话临时文件失败，类型 {}", exception.getClass().getSimpleName());
        }
    }

    private Path directory(String employeeId, String id) {
        return root.resolve(employeeId).resolve(id);
    }

    private String filename(String name) {
        if (name == null) return "";
        String clean = name.replace('\\', '/');
        clean = clean.substring(clean.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}\"]", "_").strip();
        if (clean.length() > 240) {
            throw failure(HttpStatus.BAD_REQUEST, "FILE_NAME", "附件文件名过长");
        }
        return clean;
    }

    private void checkSize(MultipartFile file, long max) {
        if (file.isEmpty()) throw failure(HttpStatus.BAD_REQUEST, "EMPTY_FILE", "请选择非空文件");
        if (file.getSize() > max) {
            throw failure(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "文件不能超过 " + max / MIB + " MiB");
        }
    }

    private ChatFailure invalidImage() {
        return failure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "FILE_TYPE", "图片格式与文件内容不一致或无法读取");
    }

    private ChatFailure invalidAudio() {
        return failure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "AUDIO_TYPE", "请上传单声道 16 位 PCM WAV 录音");
    }

    private ChatFailure failure(HttpStatus status, String code, String message) {
        return new ChatFailure(status, code, message);
    }

    public record LocalFile(String id, Path path, String name, String mediaType, long size, boolean thumbnail,
                            String purpose) {
    }
}
