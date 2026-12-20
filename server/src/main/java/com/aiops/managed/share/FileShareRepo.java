package com.aiops.managed.share;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 平台托管的共享项登记。
 *
 * <p>登记只用于「平台建过什么」的核对与审计追溯；能不能删、列表里显示什么，
 * 一律以目标机上的真实配置为准（见 {@link ShareService}）。
 */
public interface FileShareRepo extends JpaRepository<FileShare, Long> {

    List<FileShare> findByHostIdAndKindOrderByNameAsc(Long hostId, String kind);

    Optional<FileShare> findByHostIdAndKindAndName(Long hostId, String kind, String name);
}
