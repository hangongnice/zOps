package com.aiops.k8s;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface K3sJobRepo extends JpaRepository<K3sJob,String> {
    List<K3sJob> findByOwnerIdAndEditionOrderByCreatedAtDesc(Long ownerId,String edition);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from K3sJob j where j.id=:id")
    Optional<K3sJob> lock(@Param("id") String id);
}
