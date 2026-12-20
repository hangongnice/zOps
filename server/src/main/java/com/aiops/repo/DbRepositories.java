package com.aiops.repo;

import com.aiops.database.DbInstance;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/** 数据库实例登记的访问接口。 */
public final class DbRepositories {

    private DbRepositories() {}

    public interface DbInstanceRepo extends JpaRepository<DbInstance, Long> {

        /** 某个账号登记的实例（普通用户只看自己登记的，与主机一致）。 */
        List<DbInstance> findByCreatedByOrderByIdDesc(String createdBy);

        List<DbInstance> findAllByOrderByIdDesc();

        List<DbInstance> findByHostIdOrderByIdDesc(Long hostId);

        /** 账号改名时把数据库登记归属一起迁走；审计里的历史操作者名称保持不动。 */
        @Modifying
        @Query("update DbInstance d set d.createdBy = :nextName where d.createdBy = :oldName")
        int renameOwner(@Param("oldName") String oldName, @Param("nextName") String nextName);
    }
}
