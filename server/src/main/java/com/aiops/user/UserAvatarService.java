package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

@Service
public class UserAvatarService {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_EDGE = 4096;
    private static final int OUTPUT_EDGE = 160;
    private final EntityManager entities;
    private final UserRepositories.UserRepo users;

    public UserAvatarService(EntityManager entities, UserRepositories.UserRepo users) {
        this.entities = entities;
        this.users = users;
    }

    public record View(String username, String image) {
        static View from(String username, byte[] image) {
            return new View(username, image == null ? null : "data:image/png;base64," + Base64.getEncoder().encodeToString(image));
        }
    }

    @Transactional(readOnly = true)
    public View read(SysUser user) {
        UserAvatar avatar = entities.find(UserAvatar.class, user.getId());
        return View.from(user.getUsername(), avatar == null ? null : avatar.image());
    }

    @Transactional
    public View replace(Long userId, byte[] png) {
        // 锁在账号行上，首次上传与恢复默认也能按顺序完成。
        var identity = users.lockCurrentIdentity(userId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(() -> new BizException(401, "登录状态已失效，请重新登录"));
        UserAvatar current = entities.find(UserAvatar.class, userId);
        if (png == null) {
            if (current != null) entities.remove(current);
        } else if (current == null) {
            entities.persist(new UserAvatar(entities.getReference(SysUser.class, userId), png));
        } else {
            current.replace(png);
        }
        return View.from(identity.getUsername(), png);
    }

    static byte[] normalize(InputStream input, long length, String mime) throws IOException {
        String format = switch (mime == null ? "" : mime) {
            case "image/png" -> "png";
            case "image/jpeg" -> "JPEG";
            default -> throw new BizException(415, "请选择 JPG 或 PNG 图片");
        };
        if (length > MAX_BYTES) throw new BizException(413, "头像文件不能超过 2 MiB");
        byte[] raw = input.readNBytes(MAX_BYTES + 1);
        if (raw.length > MAX_BYTES) throw new BizException(413, "头像文件不能超过 2 MiB");
        try (var source = new MemoryCacheImageInputStream(new ByteArrayInputStream(raw))) {
            var readers = ImageIO.getImageReaders(source);
            if (!readers.hasNext()) throw new BizException(400, "无法读取图片，请选择完整的 JPG 或 PNG 文件");
            ImageReader reader = readers.next();
            try {
                if (!format.equalsIgnoreCase(reader.getFormatName())) throw new BizException(400, "文件内容与图片类型不一致");
                reader.setInput(source, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > MAX_EDGE || height > MAX_EDGE)
                    throw new BizException(400, "头像图片的最长边不能超过 4096 像素");
                int edge = Math.min(width, height);
                var params = reader.getDefaultReadParam();
                params.setSourceRegion(new Rectangle((width - edge) / 2, (height - edge) / 2, edge, edge));
                int sampling = Math.max(1, edge / OUTPUT_EDGE);
                params.setSourceSubsampling(sampling, sampling, 0, 0);
                reader.addIIOReadWarningListener((r, warning) -> { throw new IllegalArgumentException("invalid image"); });
                BufferedImage decoded = reader.read(0, params);
                var result = new BufferedImage(OUTPUT_EDGE, OUTPUT_EDGE, BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = result.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    graphics.drawImage(decoded, 0, 0, OUTPUT_EDGE, OUTPUT_EDGE, null);
                } finally { graphics.dispose(); }
                var out = new ByteArrayOutputStream();
                ImageIO.write(result, "png", out);
                return out.toByteArray();
            } finally { reader.dispose(); }
        } catch (IOException | IllegalArgumentException malformed) {
            throw new BizException(400, "图片解码失败，请选择完整的 JPG 或 PNG 文件");
        }
    }
}
