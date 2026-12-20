package com.aiops.team.work;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name="team_knowledge_proposal", uniqueConstraints=@UniqueConstraint(name="uq_proposal_previous", columnNames="previous_id"))
public class KnowledgeProposal {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(name="team_id", nullable=false) Long teamId;
    @Column(name="change_id") Long changeId;
    @Column(name="previous_id") Long previousId;
    @Column(name="revision", nullable=false) int revision;
    @Column(name="author_id", nullable=false) Long authorId;
    @Column(name="author_name", nullable=false, length=64) String authorName;
    @Column(name="symptom", nullable=false, columnDefinition="TEXT") String symptom;
    @Column(name="root_cause", nullable=false, columnDefinition="TEXT") String rootCause;
    @Column(name="verification", nullable=false, columnDefinition="TEXT") String verification;
    @Column(name="state", nullable=false, length=16) String state;
    @Column(name="reviewer_id") Long reviewerId;
    @Column(name="reviewer_name", length=64) String reviewerName;
    @Column(name="review_note", length=1000) String reviewNote;
    @Column(name="memory_id") Long memoryId;
    @Column(name="created_at", nullable=false) Instant createdAt;
    @Column(name="reviewed_at") Instant reviewedAt;
}
