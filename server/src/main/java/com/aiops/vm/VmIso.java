package com.aiops.vm;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 镜像库记录：平台登记过的一张 ISO。
 *
 * <p>表里只回答「谁在什么时候把哪个路径登记成了镜像」，**文件是否存在一律以
 * 目标机为准**：列表接口会逐条探测，探测不到就把状态展示成「源文件已删除」，
 * 不改库里这条记录 —— 记录是操作留痕，不该被远端的一次采样抹掉。
 */
@Entity
@Table(name = "vm_iso", uniqueConstraints = @jakarta.persistence.UniqueConstraint(name = "uk_vm_iso_host_path", columnNames = {"host_id", "path"}))
public class VmIso {

    /** 待导入：记录已建，字节还没到目标机。 */
    public static final String STATUS_PENDING = "pending";
    /** 导入中：上传或下载正在进行。 */
    public static final String STATUS_TRANSFERRING = "transferring";
    /** 就绪：路径上确实有文件。 */
    public static final String STATUS_READY = "ready";
    /** 导入失败。 */
    public static final String STATUS_FAILED = "failed";
    /** 下载已结束，文件待确认：不能停在「导入中」，也不能凭一次失败探测标成功。 */
    public static final String STATUS_UNVERIFIED = "unverified";

    /** 来源：目标机上已有的文件。 */
    public static final String SOURCE_SERVER = "server";
    /** 来源：浏览器上传。 */
    public static final String SOURCE_UPLOAD = "upload";
    /** 来源：目标机自行下载。 */
    public static final String SOURCE_DOWNLOAD = "download";

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 200)
    private String name;

    @Getter @Setter
    @Column(nullable = false, length = 40)
    private String type;

    @Getter @Setter
    @Column(nullable = false, length = 20)
    private String source;

    @Getter @Setter
    @Column(nullable = false, length = 1024)
    private String path;

    @Getter @Setter
    @Column(nullable = false, length = 20)
    private String status;

    @Getter @Setter
    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Getter @Setter
    @Column(length = 255)
    private String description;

    @Getter @Setter
    @Column(length = 500)
    private String error;

    @Getter @Setter
    @Column(name = "created_by", length = 64)
    private String createdBy;

    @Getter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
        if (status == null) {
            status = STATUS_PENDING;
        }
        if (source == null) {
            source = SOURCE_SERVER;
        }
    }
}
