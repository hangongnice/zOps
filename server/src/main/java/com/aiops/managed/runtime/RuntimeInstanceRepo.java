package com.aiops.managed.runtime;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/** 运行环境实例登记。 */
public interface RuntimeInstanceRepo extends JpaRepository<RuntimeInstance, Long> {

    List<RuntimeInstance> findByHostIdOrderByIdAsc(Long hostId);

    Optional<RuntimeInstance> findByHostIdAndName(Long hostId, String name);
}
