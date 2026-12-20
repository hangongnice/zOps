package com.aiops.vm;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface VmTemplateRepo extends JpaRepository<VmTemplate, Long> {

    List<VmTemplate> findAllByOrderByCreatedAtDesc();

    Optional<VmTemplate> findByName(String name);
}
