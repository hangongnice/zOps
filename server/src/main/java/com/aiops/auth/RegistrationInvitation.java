package com.aiops.auth;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "registration_invitation")
public class RegistrationInvitation {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name = "code_hash", nullable = false, unique = true, length = 64) String codeHash;
    @Column(name = "code_suffix", nullable = false, length = 4) String codeSuffix;
    @Column(name = "created_by", nullable = false) Long createdBy;
    @Column(name = "created_at", nullable = false) Instant createdAt = Instant.now();
    @Column(name = "used_by") Long usedBy;
    @Column(name = "used_at") Instant usedAt;
    @Column(name = "revoked_at") Instant revokedAt;
}
