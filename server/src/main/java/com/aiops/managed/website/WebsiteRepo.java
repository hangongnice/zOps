package com.aiops.managed.website;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WebsiteRepo extends JpaRepository<Website, Long> {

    List<Website> findByHostIdOrderByNameAsc(Long hostId);

    Optional<Website> findByHostIdAndName(Long hostId, String name);
}
