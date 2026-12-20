package com.aiops.vm;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface VmIsoRepo extends JpaRepository<VmIso, Long> {

    List<VmIso> findByHostIdOrderByCreatedAtDesc(Long hostId);

    Optional<VmIso> findByHostIdAndPath(Long hostId, String path);
}
