package com.aiops.config;

import com.aiops.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
/** 本地文件存储：校验图片真实类型、落盘、生成文件名。 */
@Service
public class FileStorageService {
    private static final Logger log = LoggerFactory.getLogger(FileStorageService.class);
    private static final long MAX_LOGO_BYTES = 8L * 1024 * 1024;
    private enum ImageType {
        PNG(new int[]{0x89, 0x50, 0x4E, 0x47}, "png"),
        JPEG(new int[]{0xFF, 0xD8, 0xFF}, "jpg"),
        GIF(new int[]{0x47, 0x49, 0x46, 0x38}, "gif"),
        // RIFF 只是容器头，WAV / AVI 同样是 RIFF 开头；必须再核对偏移 8 处的 "WEBP"，
        // 否则一个 .wav 会被当成 WebP 存下来，前端拿到的是一张裂开的图。
        WEBP(new int[]{0x52, 0x49, 0x46, 0x46}, "webp", 8, new int[]{0x57, 0x45, 0x42, 0x50}),
        ICO(new int[]{0x00, 0x00, 0x01, 0x00}, "ico");
        final int[] magic;
        final String ext;
        /** 额外的位置校验：偏移 {@code offset} 处还必须是 {@code magic2}。 */
        final int offset;
        final int[] magic2;

        ImageType(int[] magic, String ext) {
            this(magic, ext, 0, null);
        }

        ImageType(int[] magic, String ext, int offset, int[] magic2) {
            this.magic = magic;
            this.ext = ext;
            this.offset = offset;
            this.magic2 = magic2;
        }
    }

    @Value("${aiops.storage.upload-dir:uploads}")
    private String uploadDir;
    public Path root() {
        return Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    public static String publicUrl(String storedName) {
        return "/api/files/" + storedName;
    }

    public String saveIcon(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "没有选择文件");
        }
        if (file.getSize() > MAX_LOGO_BYTES) {
            throw new BizException(400, "图片不能超过 8 MiB（当前 "
                + (file.getSize() / 1024) + "KB）");
        }

        byte[] bytes;
        try {
            try (var input = file.getInputStream()) { bytes = input.readNBytes(32); }
        } catch (IOException e) {
            throw new BizException(400, "读取上传文件失败：" + e.getMessage());
        }
        if (bytes.length == 0) {
            throw new BizException(400, "文件内容为空");
        }

        ImageType type = detectType(bytes);
        if (type == null) {
            throw new BizException(400,
                "只支持 PNG / JPG / GIF / WebP / ICO 格式的图片。"
                    + "（校验证的是文件内容的真实类型，改成 .png 后缀的其它文件也认得出）");
        }

        String storedName = "logo-" + UUID.randomUUID().toString().replace("-", "")
            + "." + type.ext;

        try {
            Path dir = root();
            Files.createDirectories(dir);
            Path target = dir.resolve(storedName).normalize();

            if (!target.startsWith(dir)) {
                throw new BizException(400, "非法的文件路径");
            }

            try (var input = file.getInputStream()) { Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING); }
            log.info("已保存上传的图标：{}（{} 字节，{}）", storedName, bytes.length, type.ext);
            return storedName;
        } catch (IOException e) {
            log.error("保存上传文件失败", e);
            throw new BizException(500, "保存文件失败：" + e.getMessage());
        }
    }

    public byte[] read(String storedName) {
        String safe = safeName(storedName);
        Path target = root().resolve(safe).normalize();
        if (!target.startsWith(root()) || !Files.exists(target)) {
            throw new BizException(404, "文件不存在");
        }
        try {
            return Files.readAllBytes(target);
        } catch (IOException e) {
            throw new BizException(500, "读取文件失败：" + e.getMessage());
        }
    }

    public org.springframework.core.io.Resource resource(String storedName) {
        Path target = root().resolve(safeName(storedName)).normalize();
        if (!target.startsWith(root()) || !Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new BizException(404, "文件不存在");
        return new org.springframework.core.io.FileSystemResource(target);
    }

    public void deleteQuietly(String storedName) {
        if (storedName == null || storedName.isBlank()) {
            return;
        }
        try {
            String safe = safeName(storedName);
            Path target = root().resolve(safe).normalize();
            if (target.startsWith(root())) {
                Files.deleteIfExists(target);
                log.info("已删除旧图标：{}", safe);
            }
        } catch (Exception e) {
            log.warn("删除旧图标失败（忽略）：{}", e.getMessage());
        }
    }

    public boolean exists(String storedName) {
        if (storedName == null || storedName.isBlank()) {
            return false;
        }
        try {
            Path target = root().resolve(safeName(storedName)).normalize();
            return target.startsWith(root()) && Files.exists(target);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static ImageType detectType(byte[] bytes) {
        for (ImageType t : ImageType.values()) {
            if (t.magic.length > bytes.length) {
                continue;
            }
            if (!matchesAt(bytes, 0, t.magic)) {
                continue;
            }
            if (t.magic2 != null) {
                if (t.offset + t.magic2.length > bytes.length
                    || !matchesAt(bytes, t.offset, t.magic2)) {
                    // RIFF 开头的其它格式（WAV / AVI），不是 WebP
                    continue;
                }
            }
            return t;
        }
        return null;
    }

    private static boolean matchesAt(byte[] bytes, int offset, int[] magic) {
        for (int i = 0; i < magic.length; i++) {
            if ((bytes[offset + i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static String safeName(String name) {
        if (name == null || name.isBlank()) {
            throw new BizException(400, "文件名为空");
        }
        if (!name.matches("^[A-Za-z0-9._-]+$")) {
            throw new BizException(400, "文件名包含非法字符");
        }
        return name;
    }
}
