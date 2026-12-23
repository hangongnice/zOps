package com.aiops.inspect;

import com.aiops.repo.InspectRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verify the ownership predicate is applied by the actual database query. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InspectionVisibilityIntegrationTest {

    @Autowired InspectRepositories.InspectionPolicyRepo policies;
    @Autowired InspectRepositories.InspectionRunRepo runs;
    @Autowired InspectionService service;

    private InspectionPolicy policy(String owner, Long hostId) {
        InspectionPolicy p = new InspectionPolicy();
        p.setName(owner + " 巡检");
        p.setCreatedBy(owner);
        p.setHostIds(String.valueOf(hostId));
        p.setFocus("检查服务状态");
        p.setCronExpr("0 0 9 * * *");
        return policies.saveAndFlush(p);
    }

    private InspectionRun run(InspectionPolicy policy, Long hostId, String summary) {
        InspectionRun r = new InspectionRun();
        r.setPolicyId(policy.getId());
        r.setHostId(hostId);
        r.setStartedAt(Instant.now());
        r.setStatus(InspectionRun.STATUS_ABNORMAL);
        r.setSummary(summary);
        return runs.saveAndFlush(r);
    }

    @Test
    void nonAdminListOnlyContainsOwnPolicies() {
        InspectionPolicy alice = policy("alice", 703L);
        InspectionPolicy bob = policy("bob", 703L);

        var aliceView = service.list("alice", false);
        assertTrue(aliceView.stream().anyMatch(p -> p.getId().equals(alice.getId())));
        assertTrue(aliceView.stream().allMatch(p -> "alice".equals(p.getCreatedBy())));

        var bobView = service.list("bob", false);
        assertTrue(bobView.stream().anyMatch(p -> p.getId().equals(bob.getId())));
        assertTrue(bobView.stream().allMatch(p -> "bob".equals(p.getCreatedBy())));

        var adminView = service.list("bob", true);
        assertTrue(adminView.stream().anyMatch(p -> p.getId().equals(alice.getId())));
        assertTrue(adminView.stream().anyMatch(p -> p.getId().equals(bob.getId())));
    }

    @Test
    void nonOwnerCannotReadRunsWithAnyFilter() {
        InspectionPolicy alice = policy("alice", 701L);
        InspectionRun privateRun = run(alice, 701L, "private database failure");
        var page = PageRequest.of(0, 100);

        assertTrue(runs.findVisibleRuns("bob", null, null, page).isEmpty());
        assertTrue(runs.findVisibleRuns("bob", 701L, null, page).isEmpty());
        assertTrue(runs.findVisibleRuns("bob", null, alice.getId(), page).isEmpty());
        assertEquals(privateRun.getId(),
            runs.findVisibleRuns("alice", null, null, page).getFirst().getId());
    }
    @Test
    void latestKeepsEveryPolicyAndHostBeyondHistoryWindow() {
        InspectionPolicy old = policy("alice", 701L);
        assertEquals(0L, runs.lastRunId(old.getId()));
        InspectionRun original = run(old, 701L, "older host still broken");
        InspectionPolicy noisy = policy("alice", 702L);
        for (int i = 0; i < 105; i++) run(noisy, 702L, "busy history");
        InspectionPolicy healthy = policy("alice", 701L);
        InspectionRun normal = run(healthy, 701L, "another policy is healthy");
        normal.setStatus(InspectionRun.STATUS_NORMAL); runs.saveAndFlush(normal);
        InspectionRun running = run(old, 701L, "pending");
        running.setStatus(InspectionRun.STATUS_RUNNING); runs.saveAndFlush(running);
        assertEquals(running.getId().longValue(), runs.lastRunId(old.getId()));
        assertEquals(normal.getId().longValue(), runs.lastRunId(healthy.getId()));
        assertEquals(3, runs.latestByPolicyAndHost("alice", false).size());
        assertTrue(runs.latestByPolicyAndHost("alice", false).stream().anyMatch(r -> r.getId().equals(original.getId())));
        assertTrue(runs.latestByPolicyAndHost("bob", false).isEmpty());
        assertEquals(3, runs.latestByPolicyAndHost("bob", true).size());
    }
    @Test
    void newerCompletedRunRecoversOnlyItsOwnPolicyAndHost() {
        InspectionPolicy p = policy("alice", 701L);
        run(p, 701L, "old abnormal");
        InspectionRun recovered = run(p, 701L, "recovered");
        recovered.setStatus(InspectionRun.STATUS_NORMAL); runs.saveAndFlush(recovered);
        InspectionRun another = run(p, 702L, "another host abnormal");
        var latest = runs.latestByPolicyAndHost("alice", false);
        assertEquals(2, latest.size());
        assertTrue(latest.stream().anyMatch(r -> r.getId().equals(another.getId())));
        assertTrue(latest.stream().anyMatch(r -> r.getId().equals(recovered.getId())));
    }

}
