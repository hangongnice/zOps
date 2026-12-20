package com.aiops.k8s;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.domain.Pageable;
import java.util.List;

public interface K3sNodeRepo extends JpaRepository<K3sNode,Long> {
    List<K3sNode> findByJobIdOrderById(String jobId);
    List<K3sNode> findByClaimedHostIdIn(List<Long> hostIds);
    @Query("select n.jobId from K3sNode n where n.state in ('QUEUED','RUNNING','VERIFYING') group by n.jobId order by min(n.changedAt)")
    List<String> activeJobs(Pageable page);
}
