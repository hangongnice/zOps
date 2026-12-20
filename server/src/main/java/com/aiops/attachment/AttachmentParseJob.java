package com.aiops.attachment;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AttachmentParseJob {
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.config.DistributedLeaseService leases;

    private final AttachmentService attachments;
    private final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
    public AttachmentParseJob(AttachmentService attachments) { this.attachments = attachments; }

    @Scheduled(fixedDelay = 5000, initialDelay = 10000)
    public void run() {
        if (!running.compareAndSet(false, true)) return;
        try {
            Thread.startVirtualThread(() -> {
                try {
                    if (leases == null) parse();
                    else leases.reserveWork("attachment:parse").ifPresent(lease -> {
                        try { leases.runWhileOwned(lease, () -> { parse(); return null; }); }
                        finally { leases.releaseWork(lease); }
                    });
                } finally { running.set(false); }
            });
        } catch (RuntimeException error) { running.set(false); throw error; }
    }

    private void parse() {
        attachments.recoverStaged();
        attachments.processPending();
    }
}
