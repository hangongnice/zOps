package com.aiops.container;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ContainerRecordRepo extends JpaRepository<ContainerRecord, Long> {

    List<ContainerRecord> findByHostIdOrderByIdDesc(Long hostId);
}
