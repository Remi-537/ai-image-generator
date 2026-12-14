package com.kk.aiimagegeneratorbackend.image;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class ImageFiles {

    private final Path root;

    public ImageFiles(@Value("${curtain.storage}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    public String saveUpload(String employeeId, byte[] bytes) throws IOException {
        Decoded image;
        try {
            image = decode(bytes);
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择可读取的照片");
        }
        int width = image.bitmap().getWidth();
        int height = image.bitmap().getHeight();
        if (width < 240 || height < 240 || Math.max(width, height) > 8 * Math.min(width, height)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "照片宽高均需至少 240 像素，宽高比需在 1:8 至 8:1 之间");
        }
        String id = UUID.randomUUID().toString();
        Path directory = directory(employeeId, id);
        Files.createDirectories(directory);
        writeJpeg(scale(image.bitmap(), 2048), directory.resolve("upload.jpg"));
        return id;
    }

    public void saveResult(String employeeId, String id, byte[] bytes) throws IOException {
        Decoded image = decode(bytes);
        Path directory = directory(employeeId, id);
        Files.createDirectories(directory);
        writeJpeg(scale(image.bitmap(), 320), directory.resolve("thumbnail.jpg"));
        writeJpeg(scale(image.bitmap(), 1800), directory.resolve("preview.jpg"));
        Files.write(directory.resolve("original.tmp"), bytes);
        // 原图最后落盘，作为同一任务三个文件都写完的标记。
        Files.move(directory.resolve("original.tmp"), directory.resolve("original." + image.extension()),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public ImageFile upload(String employeeId, String id) {
        return jpeg(directory(employeeId, id).resolve("upload.jpg"));
    }

    public ImageFile result(String employeeId, String id, String variant) {
        Path directory = directory(employeeId, id);
        return switch (variant) {
            case "thumbnail", "preview" -> jpeg(directory.resolve(variant + ".jpg"));
            case "original" -> original(directory);
            default -> throw missing();
        };
    }

    public boolean resultSaved(String employeeId, String id) {
        Path directory = directory(employeeId, id);
        return Files.isRegularFile(directory.resolve("original.png"))
                || Files.isRegularFile(directory.resolve("original.jpg"));
    }

    public String inline(ImageFile file) throws IOException {
        return "data:" + file.type() + ";base64," + Base64.getEncoder().encodeToString(Files.readAllBytes(file.path()));
    }

    public Size size(ImageFile file) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(file.path().toFile())) {
            ImageReader reader = reader(input);
            try {
                return new Size(reader.getWidth(0), reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        }
    }

    private Decoded decode(byte[] bytes) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            ImageReader reader = reader(input);
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("jpeg") && !format.equals("png")) {
                    throw new IOException("图片格式不受支持");
                }
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 25_000_000) {
                    throw new IOException("图片尺寸过大");
                }
                return new Decoded(reader.read(0), format.equals("jpeg") ? "jpg" : "png");
            } finally {
                reader.dispose();
            }
        }
    }

    private ImageReader reader(ImageInputStream input) throws IOException {
        var readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) {
            throw new IOException("无法读取图片格式");
        }
        ImageReader reader = readers.next();
        reader.setInput(input);
        return reader;
    }

    private BufferedImage scale(BufferedImage image, int maxSide) {
        double scale = Math.min(1, (double) maxSide / Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(image, 0, 0, width, height, Color.WHITE, null);
        } finally {
            graphics.dispose();
        }
        return scaled;
    }

    private void writeJpeg(BufferedImage bitmap, Path path) throws IOException {
        if (!ImageIO.write(bitmap, "jpeg", path.toFile())) {
            throw new IOException("无法保存 JPEG 图片");
        }
    }

    private ImageFile original(Path directory) {
        Path png = directory.resolve("original.png");
        if (Files.isRegularFile(png)) {
            return new ImageFile(png, MediaType.IMAGE_PNG, "png");
        }
        return jpeg(directory.resolve("original.jpg"));
    }

    private ImageFile jpeg(Path path) {
        if (!Files.isRegularFile(path)) {
            throw missing();
        }
        return new ImageFile(path, MediaType.IMAGE_JPEG, "jpg");
    }

    private Path directory(String employeeId, String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw missing();
        }
        return root.resolve(employeeId).resolve(id);
    }

    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "图片不存在");
    }

    private record Decoded(BufferedImage bitmap, String extension) {
    }

    public record Size(int width, int height) {
    }

    public record ImageFile(Path path, MediaType type, String extension) {
    }
}
