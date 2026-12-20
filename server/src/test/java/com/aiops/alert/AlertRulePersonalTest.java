package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AlertRulePersonalTest {
    final AlertRepositories.AlertRuleRepo repo = mock(AlertRepositories.AlertRuleRepo.class);
    final AlertRepositories.OpsAlertRepo alerts = mock(AlertRepositories.OpsAlertRepo.class);
    final IdentityPolicy identity = mock(IdentityPolicy.class);
    final HostService hosts = mock(HostService.class);
    final HttpServletRequest req = mock(HttpServletRequest.class);
    final AlertRuleController controller = new AlertRuleController(repo, alerts,
        mock(UserRepositories.UserRepo.class), identity, hosts, null);

    @BeforeEach
    void setup() {
        SysUser user = new SysUser(); user.setUsername("alice"); user.setStatus(1);
        when(req.getAttribute(AuthInterceptor.ATTR_USER)).thenReturn(user);
        when(identity.personalMode()).thenReturn(true);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    AlertRule rule(String owner, String scope) {
        AlertRule rule = new AlertRule(); rule.setId(8L); rule.setCreatedBy(owner); rule.setScope(scope);
        return rule;
    }

    AlertRuleController.RuleRequest form(String scope, String ids) {
        var form = new AlertRuleController.RuleRequest(); form.setName("CPU"); form.setMetric("cpu");
        form.setThreshold(80.0); form.setScope(scope); form.setTargetIds(ids); return form;
    }

    @Test void listHidesForeignRulesAndKeepsDefaultsReadOnly() {
        when(repo.findAllByOrderByIdAsc()).thenReturn(List.of(rule("system", "all"),
            rule("bob", "owned"), rule("alice", "owned"), rule("bob", "all")));
        var result = controller.list(req).getData();
        assertEquals(2, result.size()); assertFalse(result.get(0).editable()); assertTrue(result.get(1).editable());
    }

    @Test void allMeansOnlyCurrentOwnersHostsIncludingFutureHosts() {
        controller.create(form("all", null), req);
        var capture = org.mockito.ArgumentCaptor.forClass(AlertRule.class); verify(repo).save(capture.capture());
        Host alice = new Host(); alice.setId(1L); alice.setCreatedBy("alice");
        Host bob = new Host(); bob.setId(2L); bob.setCreatedBy("bob");
        assertTrue(capture.getValue().coversHost(alice)); assertFalse(capture.getValue().coversHost(bob));
        alice.setCreatedBy("bob"); assertFalse(capture.getValue().coversHost(alice));
    }

    @Test void selectingForeignHostNeverSaves() {
        Host host = new Host(); host.setId(2L); host.setCreatedBy("bob"); when(hosts.require(2L)).thenReturn(host);
        assertEquals(403, assertThrows(BizException.class, () -> controller.create(form("hosts", "2"), req)).getCode());
        verify(repo, never()).save(any());
    }

    @Test void selectedHostRequiresCurrentManagePermission() {
        Host host = new Host(); host.setId(1L); host.setCreatedBy("alice"); when(hosts.require(1L)).thenReturn(host);
        controller.create(form("hosts", "1"), req);
        verify(hosts).assertCanManageHost(host, "alice");
        var capture = org.mockito.ArgumentCaptor.forClass(AlertRule.class); verify(repo).save(capture.capture());
        Host other = new Host(); other.setId(3L); other.setCreatedBy("alice");
        assertTrue(capture.getValue().coversHost(host)); assertFalse(capture.getValue().coversHost(other));
    }

    @Test void foreignAndDefaultIdsCannotBeUpdatedOrDeleted() {
        for (AlertRule rule : List.of(rule("bob", "owned"), rule("system", "all"))) {
            when(repo.lockById(8L)).thenReturn(Optional.of(rule));
            assertEquals(403, assertThrows(BizException.class, () -> controller.update(8L, form("all", null), req)).getCode());
            assertEquals(403, assertThrows(BizException.class, () -> controller.delete(8L, req)).getCode());
        }
        verify(repo, never()).save(any()); verify(repo, never()).deleteById(any());
    }

    @Test void ownerCanEditDisableAndDelete() {
        AlertRule rule = rule("alice", "owned"); when(repo.lockById(8L)).thenReturn(Optional.of(rule));
        var form = form("all", null); form.setEnabled(0); controller.update(8L, form, req);
        assertEquals("owned", rule.getScope()); assertEquals(0, rule.getEnabled());
        controller.delete(8L, req); verify(repo).deleteById(8L);
        verify(alerts, times(2)).resolveForRule(eq(8L), any());
    }

    @Test void teamNonAdminStillCannotManageGlobalRules() {
        when(identity.personalMode()).thenReturn(false);
        assertEquals(403, assertThrows(BizException.class, () -> controller.create(form("all", null), req)).getCode());
        verify(repo, never()).save(any());
    }
}
