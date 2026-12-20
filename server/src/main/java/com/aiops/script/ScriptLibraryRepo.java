package com.aiops.script;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ScriptLibraryRepo extends JpaRepository<ScriptLibrary, Long> {
    @Query("select s from ScriptLibrary s where s.isSystem=1 or (s.teamId is null and s.ownerId=:owner) or s.teamId in :teams order by s.updatedAt desc, s.id desc")
    List<ScriptLibrary> visible(Long owner, Collection<Long> teams);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ScriptLibrary s where s.id=:id")
    Optional<ScriptLibrary> lockById(Long id);

    Optional<ScriptLibrary> findByNameScopeAndName(String nameScope, String name);
}
