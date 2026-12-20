package com.aiops.team;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TeamHandoffChangeRepository extends JpaRepository<TeamHandoffChange, Long> {
    List<TeamHandoffChange> findByHandoffIdOrderByIdAsc(Long handoffId);
}
