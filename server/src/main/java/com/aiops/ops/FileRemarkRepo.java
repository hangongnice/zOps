package com.aiops.ops;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 文件备注的数据库访问。 */
public interface FileRemarkRepo extends JpaRepository<FileRemark, Long> {

    List<FileRemark> findByHostIdOrderByPathAsc(Long hostId);

    Optional<FileRemark> findByHostIdAndPath(Long hostId, String path);

    /** 空备注即删除；返回删掉的行数，0 表示本来就没有。 */
    long deleteByHostIdAndPath(Long hostId, String path);
}
