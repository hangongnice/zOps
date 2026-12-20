package com.aiops.agent;

import com.aiops.audit.CommandAudit;
import com.aiops.memory.FaultMemoryService;
import com.aiops.repo.UserRepositories.UserRepo;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AgentRunMemoryAdmissionTest {
    private AgentRunService service;
    private FaultMemoryService memory;

    @BeforeEach
    void setUp() {
        service = mock(AgentRunService.class, CALLS_REAL_METHODS);
        memory = mock(FaultMemoryService.class);
        var users = mock(UserRepo.class);
        var user = new SysUser();
        user.setId(7L);
        when(users.findByUsername("qa")).thenReturn(Optional.of(user));
        ReflectionTestUtils.setField(service, "faultMemory", memory);
        ReflectionTestUtils.setField(service, "userRepo", users);
    }

    private void finish(String severity) {
        var report = new AgentEvent.Report(severity, "测试结论", "实际命令证据", "fix", "verify", false, List.of(), "");
        ReflectionTestUtils.invokeMethod(service, "rememberSession", 9L, "qa", 4L,
            "检查测试主机",
            report, CommandAudit.SOURCE_AGENT);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"none", "unknown", ""})
    void healthyOrUndeterminedChecksNeverBecomeFaultExperiences(String severity) {
        finish(severity);
        verifyNoInteractions(memory);
    }

    @Test
    void actualFaultsStillRetainUnverifiedEvidenceForTheNormalMemoryWorkflow() {
        finish("medium");
        verify(memory).recordOutcomeForAgent("检查测试主机", "测试结论", "qa", 4L, 9L);
        verify(memory).rememberForAgent(9L, 4L, "检查测试主机", "测试结论", "fix", "verify", "qa");
    }
}
