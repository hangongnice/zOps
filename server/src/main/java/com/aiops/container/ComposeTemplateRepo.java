package com.aiops.container;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ComposeTemplateRepo extends JpaRepository<ComposeTemplate, Long> {
    @Query("select s from ComposeTemplate s where (s.teamId is null and s.ownerId=:owner) or s.teamId in :teams order by s.updatedAt desc, s.id desc")
    List<ComposeTemplate> visible(Long owner, Collection<Long> teams);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ComposeTemplate s where s.id=:id")
    Optional<ComposeTemplate> lockById(Long id);

    Optional<ComposeTemplate> findByNameScopeAndName(String nameScope, String name);
}
