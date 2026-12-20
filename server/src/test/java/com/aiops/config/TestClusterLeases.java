package com.aiops.config;

import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;

/** Two independent node identities using the real V118 coordination schema and database clock. */
public class TestClusterLeases {
    public final DistributedLeaseService first;
    public final DistributedLeaseService second;
    public final JdbcTemplate jdbc;

    public TestClusterLeases(DataSource db, PlatformTransactionManager tx) {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V118__distributed_coordination.sql")).execute(db);
        jdbc = new JdbcTemplate(db);
        first = new DistributedLeaseService(jdbc, tx, "test-a");
        second = new DistributedLeaseService(jdbc, tx, "test-b");
    }

    public void expire(String key) {
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.update("UPDATE distributed_task_lease "
            + "SET lease_until=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE lease_key=?", key));
    }
}
