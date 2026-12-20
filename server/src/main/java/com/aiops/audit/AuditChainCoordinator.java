package com.aiops.audit;

import com.aiops.repo.AuditRepositories.AuditRepo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public final class AuditChainCoordinator {
    private static final String SCOPE = "global";
    private record Head(long id, String hash) { }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final AuditRepo repo;

    public AuditChainCoordinator(JdbcTemplate jdbc, PlatformTransactionManager manager, AuditRepo repo) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.repo = repo;
    }

    /** Reconcile once at startup, including after a period of single-instance writes. */
    public void initialize() {
        transaction.executeWithoutResult(status -> {
            Head head = lockHead();
            repo.findTopByEntryHashNotNullOrderByIdDesc().filter(audit -> audit.getId() > head.id())
                .ifPresent(this::updateHead);
        });
    }

    CommandAudit append(CommandAudit audit) {
        return transaction.execute(status -> {
            Head head = lockHead();
            String prev = head.id() == 0
                ? repo.findTopByEntryHashNotNullOrderByIdDesc().map(CommandAudit::getEntryHash).orElse(null)
                : head.hash();
            audit.setPrevHash(prev);
            audit.setEntryHash(AuditQueryService.chainHash(prev, audit));
            CommandAudit saved = repo.saveAndFlush(audit);
            updateHead(saved);
            return saved;
        });
    }

    private Head lockHead() {
        return jdbc.queryForObject("""
            SELECT last_audit_id, last_hash FROM audit_chain_head WHERE scope_key = ? FOR UPDATE
            """, (rs, row) -> new Head(rs.getLong(1), rs.getString(2)), SCOPE);
    }

    private void updateHead(CommandAudit audit) {
        jdbc.update("""
            UPDATE audit_chain_head SET last_audit_id = ?, last_hash = ?, updated_at = CURRENT_TIMESTAMP(3)
            WHERE scope_key = ?
            """, audit.getId(), audit.getEntryHash(), SCOPE);
    }
}
