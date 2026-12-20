package com.aiops.auth;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;

public interface RegistrationInvitationRepository extends JpaRepository<RegistrationInvitation, Long> {
    Optional<RegistrationInvitation> findByCodeHash(String hash);
    List<RegistrationInvitation> findTop100ByOrderByIdDesc();
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from RegistrationInvitation i where i.codeHash = :hash")
    Optional<RegistrationInvitation> lockByCodeHash(@Param("hash") String hash);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from RegistrationInvitation i where i.id = :id")
    Optional<RegistrationInvitation> lockById(@Param("id") Long id);
}
