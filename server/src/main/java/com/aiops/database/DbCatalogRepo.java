package com.aiops.database;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DbCatalogRepo extends JpaRepository<DbCatalog, Long> {

    List<DbCatalog> findByInstanceId(Long instanceId);
}
