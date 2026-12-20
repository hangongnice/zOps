package com.aiops.deploy;

import com.aiops.common.BizException;
import com.aiops.repo.TaskRepositories;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeployGrantServiceTest {

    private final List<DeployGrant> rows = new ArrayList<>();
    private final TaskRepositories.DeployGrantRepo repo = mock(TaskRepositories.DeployGrantRepo.class);
    private final EntityManager em = mock(EntityManager.class);

    private DeployGrantService service() {
        when(repo.save(any(DeployGrant.class))).thenAnswer(inv -> {
            DeployGrant g = inv.getArgument(0);
            if (g.getId() == null) {
                g.setId((long) (rows.size() + 1));
                rows.add(g);
            }
            return g;
        });
        when(repo.findById(any())).thenAnswer(inv -> rows.stream()
            .filter(g -> g.getId().equals(inv.getArgument(0)))
            .findFirst());
        when(repo.findByUserIdAndStatus(any(), any())).thenAnswer(inv -> rows.stream()
            .filter(g -> g.getUserId().equals(inv.getArgument(0)))
            .filter(g -> g.getStatus().equals(inv.getArgument(1)))
            .toList());
        when(repo.findByUserIdOrderByRequestedAtDesc(any())).thenAnswer(inv -> rows.stream()
            .filter(g -> g.getUserId().equals(inv.getArgument(0)))
            .toList());
        when(repo.findByStatusOrderByRequestedAtDesc(any())).thenAnswer(inv -> rows.stream()
            .filter(g -> g.getStatus().equals(inv.getArgument(0)))
            .toList());
        DeployGrantService s = new DeployGrantService(repo);
        s.setEntityManager(em);
        stubConditionalUpdate();
        return s;
    }

    /**
     * 假的 EntityManager：把「只改仍是 PENDING 的行」这条条件就地模拟出来。
     *
     * <p>并发下的真实行为由集成测试（DeployGrantConcurrencyTest）在真库上验证，
     * 这里只保证单测里的状态流转跟原来一致。
     */
    private void stubConditionalUpdate() {
        Map<String, Object> params = new HashMap<>();
        String[] sql = new String[1];
        Query q = mock(Query.class);
        when(em.createQuery(anyString())).thenAnswer(inv -> {
            sql[0] = inv.getArgument(0);
            params.clear();
            return q;
        });
        when(q.setParameter(anyString(), any())).thenAnswer(inv -> {
            params.put(inv.getArgument(0), inv.getArgument(1));
            return q;
        });
        when(q.executeUpdate()).thenAnswer(inv -> {
            // 条件里的「来源状态」由查询参数给出：approve/reject 是 :pending，
            // revoke 是 :approved —— 这里不写死，否则换个动作就测不出条件效果。
            String expectedStatus = params.containsKey("pending")
                ? (String) params.get("pending")
                : (String) params.get("approved");
            if (expectedStatus == null) {
                return 0;
            }
            // 批量收回：where g.userId = :userId 且（永久授权或未过期）
            if (sql[0].contains("g.userId")) {
                Instant now = (Instant) params.get("now");
                int changed = 0;
                for (DeployGrant row : rows) {
                    if (!row.getUserId().equals(params.get("userId"))
                        || !expectedStatus.equals(row.getStatus())
                        || (row.getExpiresAt() != null && !row.getExpiresAt().isAfter(now))) {
                        continue;
                    }
                    row.setStatus((String) params.get("status"));
                    row.setReviewedBy((String) params.get("reviewer"));
                    row.setReviewedAt(now);
                    changed++;
                }
                return changed;
            }
            DeployGrant row = rows.stream()
                .filter(g -> g.getId().equals(params.get("id")))
                .findFirst()
                .orElse(null);
            if (row == null || !expectedStatus.equals(row.getStatus())) {
                return 0;
            }
            row.setStatus((String) params.get("status"));
            row.setReviewedBy((String) params.get("reviewer"));
            row.setReviewedAt((Instant) params.get("now"));
            if (sql[0].contains("g.expiresAt")) {
                row.setExpiresAt((Instant) params.get("expires"));
            }
            if (sql[0].contains("g.reviewNote")) {
                row.setReviewNote((String) params.get("note"));
            }
            return 1;
        });
    }

    private DeployGrant granted(Long userId, Instant expiresAt) {
        DeployGrant g = new DeployGrant();
        g.setId((long) (rows.size() + 1));
        g.setUserId(userId);
        g.setStatus(DeployGrant.STATUS_APPROVED);
        g.setPurpose("测试");
        g.setRequestedAt(Instant.now());
        g.setExpiresAt(expiresAt);
        rows.add(g);
        return g;
    }

    @Test
    void validGrantIsRecognized() {
        granted(7L, Instant.now().plus(1, ChronoUnit.HOURS));
        assertTrue(service().hasValidGrant(7L));
    }

    @Test
    void expiredGrantIsNotValid() {
        granted(7L, Instant.now().minus(1, ChronoUnit.MINUTES));
        assertFalse(service().hasValidGrant(7L));
    }

    @Test
    void permanentGrantNeverExpires() {
        granted(7L, null);
        assertTrue(service().hasValidGrant(7L));
    }

    @Test
    void pendingIsNotValid() {
        DeployGrant g = new DeployGrant();
        g.setId(1L);
        g.setUserId(7L);
        g.setStatus(DeployGrant.STATUS_PENDING);
        g.setPurpose("测试");
        rows.add(g);
        assertFalse(service().hasValidGrant(7L));
    }

    @Test
    void duplicateRequestReturnsExistingPending() {
        DeployGrantService s = service();
        DeployGrant first = s.request(7L, "装 MySQL", null);
        DeployGrant second = s.request(7L, "再装一次", null);
        assertEquals(first.getId(), second.getId(), "已有待审申请时不应重复创建");
        assertEquals(1, rows.size());
    }

    @Test
    void approveOnlyWorksOnPending() {
        DeployGrant g = granted(7L, null);
        assertThrows(BizException.class, () -> service().approve(g.getId(), "admin", null));
    }

    @Test
    void revokeOnlyWorksOnApproved() {
        DeployGrant g = new DeployGrant();
        g.setId(1L);
        g.setUserId(7L);
        g.setStatus(DeployGrant.STATUS_PENDING);
        g.setPurpose("测试");
        rows.add(g);
        assertThrows(BizException.class, () -> service().revoke(g.getId(), "admin"));
    }

    @Test
    void approveSetsExpiry() {
        DeployGrantService s = service();
        DeployGrant req = s.request(7L, "装 MySQL", "计划");
        Instant expires = Instant.now().plus(2, ChronoUnit.HOURS);
        DeployGrant approved = s.approve(req.getId(), "admin", expires);
        assertEquals(DeployGrant.STATUS_APPROVED, approved.getStatus());
        assertEquals(expires, approved.getExpiresAt());
        assertEquals("admin", approved.getReviewedBy());
    }

    @Test
    void blankPurposeIsRejected() {
        assertThrows(BizException.class, () -> service().request(7L, "  ", null));
    }

    @Test
    void missingGrantThrowsNotFound() {
        assertThrows(BizException.class, () -> service().approve(999L, "admin", null));
    }

    @Test
    void directGrantIsImmediatelyValid() {
        DeployGrantService s = service();
        s.grantDirectly(7L, "管理员授予", "admin", Instant.now().plus(1, ChronoUnit.DAYS));
        assertTrue(s.hasValidGrant(7L));
    }

    @Test
    void otherUsersGrantDoesNotApply() {
        granted(8L, null);
        assertFalse(service().hasValidGrant(7L));
    }

    @Test
    void unsupportedIdLookupIsHandled() {
        Optional<DeployGrant> none = Optional.empty();
        when(repo.findById(12345L)).thenReturn(none);
        assertThrows(BizException.class, () -> service().reject(12345L, "admin", "不行"));
    }
}
