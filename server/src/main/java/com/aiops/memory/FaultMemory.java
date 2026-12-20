package com.aiops.memory;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/** 一条故障经验（表 fault_memory）。 */
@Entity
@Table(name = "fault_memory")
public class FaultMemory {

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter
    @Column(name = "owner_id") private Long ownerId;
    @Getter
    @Column(name = "team_id") private Long teamId;
    public void setTeamId(Long v) { teamId = v; }
    @Getter
    @Column(nullable = false) private Integer verified = 0;
    @Getter
    @Column(name = "verification_note", length = 1000) private String verificationNote;
    public void setOwnerId(Long v) { ownerId = v; }
    public void setVerified(Integer v) { verified = v; }
    public void setVerificationNote(String v) { verificationNote = v; }


    @Getter @Setter
    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String symptom;

    @Getter @Setter
    @Lob
    @Column(name = "root_cause", nullable = false, columnDefinition = "TEXT")
    private String rootCause;

    @Getter
    @Lob @Column(columnDefinition = "TEXT")
    private String applicability;
    @Getter
    @Lob @Column(name = "learning_steps", columnDefinition = "TEXT")
    private String procedure;
    @Getter
    @Lob @Column(columnDefinition = "TEXT")
    private String evidence;
    @Getter
    @Column(nullable = false)
    private Integer revision = 1;
    @jakarta.persistence.Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    public void setApplicability(String v) { applicability = v; }
    public void setProcedure(String v) { procedure = v; }
    public void setEvidence(String v) { evidence = v; }
    public void setRevision(Integer v) { revision = v; }

    @Getter @Setter
    @Lob
    @Column(name = "fix_command", columnDefinition = "TEXT")
    private String fixCommand;

    @Getter @Setter
    @Lob
    @Column(name = "verify_command", columnDefinition = "TEXT")
    private String verifyCommand;

    @Getter @Setter
    @Column(name = "source_session_id")
    private Long sourceSessionId;

    @Getter @Setter
    @Column(name = "host_id")
    private Long hostId;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String fingerprint;

    @Getter @Setter
    @Column(name = "hit_count", nullable = false)
    private Integer hitCount = 0;

    @Getter @Setter
    @Column(name = "success_count", nullable = false)
    private Integer successCount = 0;

    @Getter @Setter
    @Column(name = "failure_count", nullable = false)
    private Integer failureCount = 0;

    @Getter @Setter
    @Column(nullable = false)
    private Integer enabled = 1;

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
