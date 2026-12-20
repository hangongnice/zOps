package com.aiops.team.work;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public final class WorkRepositories {
    private WorkRepositories() {}

    public interface Changes extends JpaRepository<WorkChange,Long> {
        boolean existsByTeamIdAndState(Long teamId,String state);
        List<WorkChange> findByTeamIdAndHostId(Long teamId, Long hostId);
        boolean existsByTeamIdAndHostIdAndState(Long teamId, Long hostId, String state);
        Optional<WorkChange> findByAlertId(Long alertId);
        List<WorkChange> findByTeamIdAndStateOrderByUpdatedAtDesc(Long teamId, String state);
        List<WorkChange> findTop100ByTeamIdAndStateOrderByUpdatedAtDesc(Long teamId, String state);
        List<WorkChange> findByTeamIdAndOwnerIdAndState(Long teamId, Long ownerId, String state);
    }

    public interface Events extends JpaRepository<WorkEvent,Long> {
        List<WorkEvent> findByChangeIdOrderByIdAsc(Long changeId);
        Optional<WorkEvent> findByKindAndRefId(String kind, Long refId);
        List<WorkEvent> findByKindAndRefIdIn(String kind, Collection<Long> refIds);
    }

    public interface Proposals extends JpaRepository<KnowledgeProposal,Long> {
        List<KnowledgeProposal> findByTeamIdOrderByIdDesc(Long teamId);
        List<KnowledgeProposal> findByTeamIdAndAuthorIdOrderByIdDesc(Long teamId, Long authorId);
        boolean existsByTeamIdAndState(Long teamId,String state);
        boolean existsByTeamIdAndChangeIdInAndState(Long teamId, Collection<Long> ids, String state);
        boolean existsByPreviousId(Long previousId);
    }
}
