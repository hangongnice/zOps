package com.aiops.ops;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.multipart.support.StandardMultipartHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.concurrent.Semaphore;

/** 独立 Servlet 让旧上传使用自己的容器 multipart 目录与限额；鉴权仍由 AuthInterceptor Filter 完成。 */
@Configuration
public class LegacyMultipartUpload {
    @Bean
    ServletRegistrationBean<UploadServlet> legacyUploadServlet(
            FileTransferController controller,
            @Value("${aiops.legacy-upload.temp-dir:${java.io.tmpdir}/opsmind-legacy-upload}") String directory,
            @Value("${aiops.legacy-upload.max-file-bytes:268435456}") long maxFileBytes,
            @Value("${aiops.legacy-upload.max-concurrent:2}") int maxConcurrent) throws IOException {
        if (maxFileBytes <= 0 || maxFileBytes > 10L * 1024 * 1024 * 1024 || maxConcurrent <= 0 || maxConcurrent > 16) {
            throw new IllegalArgumentException("旧上传预算配置无效");
        }
        Path dir = Path.of(directory).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        if (Files.getFileStore(dir).supportsFileAttributeView("posix"))
            Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        long maxRequestBytes = Math.addExact(maxFileBytes, 1024 * 1024);
        var servlet = new UploadServlet(controller, dir, maxRequestBytes, maxConcurrent);
        var registration = new ServletRegistrationBean<>(servlet, "/api/ops/files/upload");
        registration.setName("legacyFileUpload");
        registration.setMultipartConfig(new MultipartConfigElement(dir.toString(), maxFileBytes, maxRequestBytes, 0));
        registration.setLoadOnStartup(1);
        return registration;
    }

    static final class UploadServlet extends HttpServlet {
        private static final Logger log = LoggerFactory.getLogger(UploadServlet.class);
        private final FileTransferController controller;
        private final Path directory;
        private final long maxRequestBytes;
        private final Semaphore slots;
        private final UsableSpace usableSpace;
        @FunctionalInterface interface UsableSpace { long get() throws IOException; }
        private final Object reserveLock = new Object();
        private long reserved;
        private final ObjectMapper json = new ObjectMapper();

        UploadServlet(FileTransferController controller, Path directory, long maxRequestBytes, int maxConcurrent) {
            this(controller, directory, maxRequestBytes, maxConcurrent,
                () -> Files.getFileStore(directory).getUsableSpace());
        }

        UploadServlet(FileTransferController controller, Path directory, long maxRequestBytes, int maxConcurrent, UsableSpace usableSpace) {
            this.controller = controller;
            this.directory = directory;
            this.maxRequestBytes = maxRequestBytes;
            this.slots = new Semaphore(maxConcurrent);
            this.usableSpace = usableSpace;
        }

        @Override protected void doPost(HttpServletRequest req, HttpServletResponse res) throws IOException {
            if (!(req.getAttribute(AuthInterceptor.ATTR_USER) instanceof SysUser)) {
                reply(res, 401, "登录状态已失效，请重新登录", null); return;
            }
            long length = req.getContentLengthLong();
            if (length > maxRequestBytes) { reply(res, 413, "上传文件超过旧入口大小限制，请使用分片上传", null); return; }
            if (!slots.tryAcquire()) { reply(res, 429, "旧上传通道繁忙，请稍后重试", null); return; }
            long reservation = length < 0 ? maxRequestBytes : length;
            boolean reservedHere = false;
            Collection<Part> parts = null;
            try {
                synchronized (reserveLock) {
                    long available = usableSpace.get();
                    if (reservation > available - reserved) {
                        reply(res, 507, "旧上传临时空间不足，请释放空间或使用分片上传", null); return;
                    }
                    reserved += reservation;
                    reservedHere = true;
                }
                try {
                    parts = req.getParts();
                } catch (IllegalStateException oversized) {
                    reply(res, 413, "上传文件超过旧入口大小限制，请使用分片上传", null); return;
                }
                var wrapped = new StandardMultipartHttpServletRequest(req);
                String hostIdText = wrapped.getParameter("hostId");
                long hostId;
                try { hostId = Long.parseLong(hostIdText); }
                catch (RuntimeException e) { reply(res, 400, "主机编号不合法", null); return; }
                var file = wrapped.getFile("file");
                if (file == null) { reply(res, 400, "请选择要上传的文件", null); return; }
                var result = controller.upload(hostId, wrapped.getParameter("remotePath"), file, req);
                reply(res, 200, null, result);
            } catch (BizException e) {
                reply(res, e.getCode(), e.getMessage(), null);
            } catch (IllegalStateException e) {
                reply(res, 502, "目标主机未接受文件，请检查目标是否已存在或目录是否可写", null);
            } catch (ServletException e) {
                String cause = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
                boolean oversized = cause.contains("size") || cause.contains("exceed") || cause.contains("limit");
                reply(res, oversized ? 413 : 400, oversized ? "上传文件超过旧入口大小限制，请使用分片上传" : "上传内容格式不正确", null);
            } catch (IOException e) {
                String detail = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
                boolean full = detail.contains("no space") || detail.contains("not enough space") || detail.contains("disk full");
                reply(res, full ? 507 : 400, full ? "旧上传临时空间不足，请释放空间或使用分片上传" : "上传中断或临时文件读取失败", null);
            } catch (RuntimeException e) {
                log.warn("旧上传处理失败：{}", e.toString());
                reply(res, 500, "上传处理失败，请检查服务器状态", null);
            } finally {
                if (parts != null) for (Part part : parts) {
                    try { part.delete(); } catch (IOException e) { log.warn("清理旧上传临时文件失败：{}", e.toString()); }
                }
                if (reservedHere) synchronized (reserveLock) { reserved -= reservation; }
                slots.release();
            }
        }

        private void reply(HttpServletResponse response, int status, String message, Object result) throws IOException {
            if (response.isCommitted()) return;
            response.setStatus(status);
            response.setContentType("application/json;charset=UTF-8");
            Object body = result == null ? ApiResponse.error(status, message) : result;
            response.getWriter().write(json.writeValueAsString(body));
        }
    }
}
