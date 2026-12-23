package com.aiops.repo;

import com.aiops.host.Host;
import com.aiops.host.HostListRow;
import com.aiops.host.HostSummaryRow;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Host 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class HostRepositories {

    public interface HostRepo extends JpaRepository<Host, Long> {
        List<Host> findAllByOrderByIdDesc();

        @Query("select h.id from Host h")
        java.util.Set<Long> currentHostIds();

        @Query("select h.id from Host h where trim(h.hostKeyFp) <> ''")
        java.util.Set<Long> pollableHostIds();

        List<Host> findByHostIgnoreCaseAndHostKeyFpIsNotNull(String host);

        interface SearchOwner {
            Long getId();
            Long getTeamId();
        }

        @Query("select h.id as id, h.teamId as teamId from Host h where h.id in :ids")
        List<SearchOwner> searchOwners(@Param("ids") Collection<Long> ids);

        // 所有投影共用同一可见范围。团队版下，创建人只能凭归属查看无团队主机。
        String VISIBLE_SCOPE = """
             from Host h
             where (:internal = true
                or (h.createdBy = :operator and (:personal = true or h.teamId is null))
                or h.teamId in :teamIds)
            """;
        String VISIBLE = VISIBLE_SCOPE + " order by h.id desc";

        @Query("select h" + VISIBLE_SCOPE + " and h.id in :ids")
        List<Host> findVisibleSubset(@Param("operator") String operator, @Param("internal") boolean internal,
                                     @Param("personal") boolean personal, @Param("teamIds") Collection<Long> teamIds,
                                     @Param("ids") Collection<Long> ids);

        @Query("select h" + VISIBLE)
        List<Host> findVisible(@Param("operator") String operator, @Param("internal") boolean internal,
                               @Param("personal") boolean personal, @Param("teamIds") Collection<Long> teamIds);

        @Query("""
            select new com.aiops.host.HostListRow(
                h.id, h.name, h.host, h.port, h.username, h.osDesc, h.hostKeyType, h.hostKeyFp, h.note,
                h.createdBy, h.createdAt, h.updatedAt, h.env, h.room, h.tags, h.owner,
                h.specCpu, h.specMemMb, h.specDiskGb, h.expireAt, h.status, h.lastCheckAt, h.lastCheckError,
                h.teamId, h.authType, h.privateKeyEnc is not null, h.passphraseEnc is not null,
                h.sshVerifiedAt, h.sshVerifiedConfig,
                case when h.sshVerifiedAt is not null and h.sshVerifiedConfig is not null then h.passwordEnc end,
                case when h.sshVerifiedAt is not null and h.sshVerifiedConfig is not null then h.privateKeyEnc end,
                case when h.sshVerifiedAt is not null and h.sshVerifiedConfig is not null then h.passphraseEnc end)
            """ + VISIBLE)
        List<HostListRow> findVisibleRows(@Param("operator") String operator, @Param("internal") boolean internal,
                                          @Param("personal") boolean personal, @Param("teamIds") Collection<Long> teamIds);

        @Query("select h.id" + VISIBLE_SCOPE + " and h.id in :ids")
        List<Long> findVisibleIdsIn(@Param("operator") String operator, @Param("internal") boolean internal,
                                    @Param("personal") boolean personal, @Param("teamIds") Collection<Long> teamIds,
                                    @Param("ids") Collection<Long> ids);

        @Query("select h.id" + VISIBLE)
        List<Long> findVisibleIds(@Param("operator") String operator, @Param("internal") boolean internal,
                                  @Param("personal") boolean personal, @Param("teamIds") Collection<Long> teamIds);

        @Query("select new com.aiops.host.HostSummaryRow(h.id, h.name, h.host, h.port, h.status, h.osDesc, h.lastCheckAt)"
            + VISIBLE)
        List<HostSummaryRow> findVisibleSummaries(@Param("operator") String operator, @Param("internal") boolean internal,
                                                  @Param("personal") boolean personal, @Param("teamIds") Collection<Long> teamIds);

        @Query("""
            select h.id from Host h join TeamMember m on m.teamId=h.teamId
            join Team t on t.id=m.teamId
            where t.dissolvedAt is null and m.userId=:uid and m.role=:role
            order by h.id desc
            """)
        List<Long> idsForCurrentRole(@Param("uid") Long uid, @Param("role") com.aiops.team.TeamRole role);

        @Query("""
            select new com.aiops.host.HostSummaryRow(h.id, h.name, h.host, h.port, h.status, h.osDesc, h.lastCheckAt)
            from Host h order by h.id desc
            """)
        List<HostSummaryRow> allSummaries();

        interface NameRow {
            Long getId();
            String getName();
        }

        List<NameRow> findNamesByIdIn(Collection<Long> ids);

        /** 企业版：团队成员共享的主机。 */
        List<Host> findByTeamIdInOrderByIdDesc(List<Long> teamIds);

        long countByTeamId(Long teamId);

        interface TeamTotals {
            Long getTeamId();
            int getHosts();
            int getOccupied();
        }

        @Query("""
            select h.teamId as teamId, count(distinct h.id) as hosts, count(distinct l.resourceId) as occupied
            from Host h left join ResourceLock l on l.resourceId = h.id and l.resourceType = :type and l.expiresAt > :now
            where h.teamId in :ids group by h.teamId
            """)
        List<TeamTotals> teamTotals(@Param("ids") List<Long> ids, @Param("type") com.aiops.collaboration.ResourceType type,
                                    @Param("now") java.time.Instant now);

        @Query("select h.teamId from Host h where h.id = :id")
        Optional<Long> findTeamIdById(@Param("id") Long id);

        Optional<Host> findByHostAndPortAndUsername(String host, Integer port, String username);

        /** 账号改名时把主机归属一起迁移（created_by 存的是用户名）。 */
        List<Host> findByCreatedBy(String createdBy);

        /**
         * 行锁：告警判定按主机串行化，避免同一主机同一规则并发“先查后插”。
         *
         * <p>锁必须在一个事务里持有到判定结束；调用方见 AlertEngine.evaluate。
         */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select h from Host h where h.id = :id")
        Optional<Host> lockById(@Param("id") Long id);

        /** 按创建人统计主机数（管理员总览用，避免把整行实体拉出来）。 */
        @Query("select h.createdBy, count(h) from Host h group by h.createdBy")
        List<Object[]> countByOwner();

        /** 主机 id 到显示名的映射（看板最近动态用）。 */
        @Query("select h.id, h.name from Host h")
        List<Object[]> idAndName();

        /** 建过主机的用户名（运营分析漏斗用）。 */
        @Query("select distinct h.createdBy from Host h where h.createdBy is not null")
        List<String> distinctOwners();
    }

    public interface HostGroupRepo extends JpaRepository<com.aiops.group.HostGroup, Long> {
        List<ResourceOwner> findOwnersByIdIn(List<Long> ids);

        @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "hostIds")
        List<com.aiops.group.HostGroup> findByCreatedByOrderByIdDesc(String createdBy);

        Optional<com.aiops.group.HostGroup> findByCreatedByAndName(String createdBy, String name);

        /** 账号改名时把资源对象的归属一起迁走，否则本人看不到、也用不了自己的对象。 */
        @Modifying
        @Query("update HostGroup g set g.createdBy = :newName where g.createdBy = :oldName")
        int renameOwner(@Param("oldName") String oldName, @Param("newName") String newName);
    }
}
