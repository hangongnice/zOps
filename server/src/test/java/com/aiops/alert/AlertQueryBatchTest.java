package com.aiops.alert;

import com.aiops.host.Host;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class AlertQueryBatchTest {
    @Autowired AlertController controller;
    @Autowired AlertRepositories.OpsAlertRepo alerts;
    @Autowired HostRepositories.HostRepo hosts;
    @Autowired UserRepositories.UserRepo users;
    @Autowired EntityManagerFactory emf;
    @Test void hundredAlertsOnOneOrManyHostsPreservePermissionsAndMeasureQueries() {
        var one = account("batch_one"); var many = account("batch_many");
        Host shared = host("one", one.getUsername());
        for (int i=0; i<100; i++) alert(shared, 10000L+i, one.getId());
        for (int i=0; i<100; i++) alert(host("host-"+i, many.getUsername()), 20000L+i, many.getId());
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        boolean previouslyEnabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            long concentrated = measure(one, stats); long scattered = measure(many, stats);
            System.out.println("ALERT_QUERY_COUNTS one_host="+concentrated+" hundred_hosts="+scattered);
            assertTrue(concentrated <= 10, "单主机告警查询不应按告警数量增长");
            assertTrue(scattered <= 10, "多主机告警查询不应逐主机增长");
        } finally { stats.setStatisticsEnabled(previouslyEnabled); }
    }
    private long measure(SysUser user, org.hibernate.stat.Statistics stats) {
        var request = new MockHttpServletRequest(); request.setAttribute(AuthInterceptor.ATTR_USER, user);
        stats.clear(); var rows=controller.list(null, null, 100, 0, request).getData();
        long count=stats.getPrepareStatementCount();
        assertEquals(100, rows.size()); assertTrue(rows.stream().allMatch(AlertController.AlertView::canOperate));
        return count;
    }
    private SysUser account(String name) {
        var u=new SysUser(); u.setUsername(name); u.setPassword("x"); u.setRole(SysUser.ROLE_USER); u.setStatus(1); return users.save(u);
    }
    private Host host(String name,String owner) {
        var h=new Host();h.setName(name);h.setHost(name+".example.invalid");h.setPort(22);h.setUsername("test");h.setPasswordEnc("x");h.setCreatedBy(owner);return hosts.save(h);
    }
    private void alert(Host h,long rule,Long owner) {
        var a=new OpsAlert();a.setRuleId(rule);a.setRuleName("test");a.setHostId(h.getId());a.setHostName(h.getName());
        a.setAlertScope(OpsAlert.SCOPE_OWNER);a.setScopeOwnerId(owner);a.setMetric("cpu");a.setLevel("warning");
        a.setFirstAt(Instant.now());a.setLastAt(Instant.now());alerts.save(a);
    }
}
