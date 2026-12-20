package com.aiops.alert;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import java.time.Instant;
import java.util.List;

public final class AlertPushRepositories {
    private AlertPushRepositories() {}
    public interface Routes extends JpaRepository<AlertPushRoute,Long> {
        List<AlertPushRoute> findByOwnerId(Long user);
        @Query("select r from AlertPushRoute r where r.priority=?1 and exists (select c.id from GatewayChannel c "
            + "where c.id=r.channelId and c.ownerId=r.ownerId and c.enabled=true and c.generation=r.generation)")
        List<AlertPushRoute> activeForPriority(String priority);
        boolean existsByOwnerIdAndPriorityAndChannelIdAndRecipientAndGeneration(Long owner,String priority,String channel,String recipient,long generation);
    }
    public interface Deliveries extends JpaRepository<AlertPushDelivery,Long> {
        @Query("select d.id from AlertPushDelivery d where d.state in ('QUEUED','WAITING') and d.nextAttempt<=?1 order by d.priority,d.id")
        List<Long> pending(Instant now,Pageable paging);
        @Modifying @Query("update AlertPushDelivery d set d.state='SENDING',d.reason='',d.updated=?2 where d.id=?1 "
            + "and d.state in ('QUEUED','WAITING') and d.nextAttempt<=?2")
        int claim(Long id,Instant now);
        @Modifying @Query("update AlertPushDelivery d set d.state='WAITING',d.reason=?2,d.updated=?3,d.nextAttempt=?4 where d.id=?1 and d.state='SENDING'")
        int defer(Long id,String reason,Instant now,Instant next);
        @Modifying @Query("update AlertPushDelivery d set d.state=?3,d.reason=?4,d.updated=?5 where d.id=?1 and d.state=?2")
        int transition(Long id,String from,String to,String reason,Instant at);
        @Modifying @Query("update AlertPushDelivery d set d.state='UNKNOWN',d.reason='投递中断，平台收件结果待核对',d.updated=?2 where d.state='SENDING' and d.updated<?1")
        int expireClaims(Instant before,Instant now);
        @Modifying @Query("delete from AlertPushDelivery d where d.state not in ('QUEUED','WAITING','SENDING') and d.updated<?1")
        int purge(Instant before);
        List<AlertPushDelivery> findTop30ByOwnerIdOrderByIdDesc(Long ownerId);
    }
}
