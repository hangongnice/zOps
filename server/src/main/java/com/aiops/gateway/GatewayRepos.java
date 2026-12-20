package com.aiops.gateway;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.domain.Pageable;
import java.util.*;

public final class GatewayRepos {
    private GatewayRepos() {}
    public interface Channels extends JpaRepository<GatewayChannel,String> {
        Optional<GatewayChannel> findByOwnerIdAndProvider(Long ownerId, String provider);
        List<GatewayChannel> findByOwnerId(Long ownerId);
        Optional<GatewayChannel> findByAppSlot(String appSlot);
        @Query("select c from GatewayChannel c where c.enabled=true and c.provider=?1 and exists "
            + "(select u.id from SysUser u where u.id=c.ownerId and u.status=1)")
        List<GatewayChannel> active(String provider);
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select c from GatewayChannel c where c.id=?1")
        Optional<GatewayChannel> locked(String id);
    }
    public interface Messages extends JpaRepository<GatewayMessage,Long> {
        boolean existsByChannelIdAndEventKey(String channelId,String key);
        long countByChannelIdAndCreatedGreaterThan(String channelId,long cutoff);
        long countByChannelIdAndStateIn(String channelId,List<String> states);
        @Query("select m.id from GatewayMessage m where m.urgent=true and m.state in ('QUEUED','READY') order by m.id")
        List<Long> urgent(Pageable page);

        @Query("select m.id from GatewayMessage m where m.urgent=false and m.state in ('QUEUED','READY') and not exists "
            + "(select prev.id from GatewayMessage prev where prev.channelId=m.channelId and prev.id<m.id "
            + "and prev.state in ('QUEUED','GENERATING','READY','SENDING')) order by m.id")
        List<Long> waiting(Pageable page);
        @Modifying @Query("update GatewayMessage m set m.state=?3,m.updated=?4 where m.id=?1 and m.state=?2")
        int transition(Long id,String from,String to,long now);
        @Modifying @Query("update GatewayMessage m set m.state='READY',m.answer=?2,m.updated=?3 where m.id=?1 and m.state='GENERATING'")
        int ready(Long id,String answer,long now);
        Optional<GatewayMessage> findFirstByChannelIdAndGenerationAndSenderAndThreadAndCreatedGreaterThanOrderByIdDesc(String channelId,long generation,String sender,String thread,long cutoff);
        List<GatewayMessage> findTop8ByChannelIdAndGenerationAndSenderAndThreadAndStateOrderByIdDesc(String channelId,long generation,String sender,String thread,String state);
        @Modifying @Query("delete from GatewayMessage m where m.channelId=?1")
        void clearChannel(String id);
        @Modifying @Query("update GatewayMessage m set m.state='UNKNOWN' where m.state in ('GENERATING','SENDING') and m.updated<?1")
        int expireLeases(long cutoff);
        @Modifying @Query("delete from GatewayMessage m where m.created<?1 and m.state in ('DONE','FAILED','UNKNOWN','CANCELLED')")
        int prune(long cutoff);
    }
    public interface Threads extends JpaRepository<GatewayThread,Long> {
        Optional<GatewayThread> findByChannelIdAndGenerationAndSenderAndThread(String channelId,long generation,String sender,String thread);
        List<GatewayThread> findByChannelIdAndGenerationAndSenderOrderByUpdatedMsDesc(String channelId,long generation,String sender);
        Optional<GatewayThread> findByAgentSessionId(Long agentSessionId);
        @Modifying @Query("delete from GatewayThread t where t.channelId=?1")
        void clearChannel(String id);
    }

    public interface HomeDeliveries extends JpaRepository<GatewayHomeDelivery, Long> {
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        Optional<GatewayHomeDelivery> findByChannelIdAndCategoryAndEventKeyAndRecipient(String channelId, String category, String eventKey, String recipient);
        List<GatewayHomeDelivery> findTop30ByOwnerIdOrderByIdDesc(Long ownerId);
        @Query("select d.id from GatewayHomeDelivery d where d.state in ('QUEUED','WAITING') and d.nextAttempt<=?1 order by d.nextAttempt,d.id")
        List<Long> due(long now, Pageable page);
        @Modifying @Query("update GatewayHomeDelivery d set d.state='SENDING', d.updated=?2,d.attempts=d.attempts+1 where d.id=?1 and d.state in ('QUEUED','WAITING') and d.nextAttempt<=?2")
        int claim(long id, long now);
        @Modifying @Query("update GatewayHomeDelivery d set d.state=?2,d.reason=?3,d.updated=?4,d.nextAttempt=?5 where d.id=?1 and d.state='SENDING'")
        int finish(long id, String state, String reason, long updated, long nextAttempt);
        @Modifying @Query("update GatewayHomeDelivery d set d.state='UNKNOWN',d.reason='发送中断，平台是否收件待核对',d.updated=?2 where d.state='SENDING' and d.updated<?1")
        int expireSending(long before, long now);
        @Modifying @Query("update GatewayHomeDelivery d set d.state='EXPIRED',d.reason='已过发送期限',d.updated=?1 where d.state in ('QUEUED','WAITING') and d.expires<=?1")
        int expireWaiting(long now);
        @Modifying @Query("delete from GatewayHomeDelivery d where d.state not in ('QUEUED','WAITING','SENDING') and d.updated<?1")
        int purge(long before);
    }
}
