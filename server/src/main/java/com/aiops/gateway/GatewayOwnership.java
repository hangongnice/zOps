package com.aiops.gateway;

import com.aiops.config.DistributedLeaseService;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 同一时刻仅一台节点持有 IM 连接、轮询和审批队列。 */
@Component
@ConditionalOnProperty(name="aiops.cluster.multi-instance-enabled", havingValue="true")
final class GatewayOwnership {
    private final DistributedLeaseService leases;
    private DistributedLeaseService.LeaseHandle held;

    GatewayOwnership(DistributedLeaseService leases) { this.leases = leases; }

    synchronized boolean owns() {
        try {
            if (held == null) held = leases.reserveWork("gateway:consumer").orElse(null);
            if (held == null) return false;
            leases.requireWorkLease(held);
            return true;
        } catch (RuntimeException lost) {
            release();
            return false;
        }
    }

    @PreDestroy synchronized void release() {
        if (held == null) return;
        leases.releaseWork(held);
        held = null;
    }
}
