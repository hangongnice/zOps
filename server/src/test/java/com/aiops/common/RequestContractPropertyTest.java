package com.aiops.common;

import jakarta.validation.Validation;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RequestContractPropertyTest {
    private static final Map<Class<?>, String> EXPECTED = Map.ofEntries(
        Map.entry(com.aiops.team.TeamController.CreateTeamRequest.class, "name description"),
        Map.entry(com.aiops.team.TeamController.InviteMemberRequest.class, "userId role"),
        Map.entry(com.aiops.team.TeamController.UpdateRoleRequest.class, "role successorId"),
        Map.entry(com.aiops.team.TeamController.DefaultTeamRequest.class, "teamId"),
        Map.entry(com.aiops.team.TeamApprovalController.SubmitRequest.class, "hostId changeId command reason"),
        Map.entry(com.aiops.team.TeamApprovalController.ReviewRequest.class, "note"),
        Map.entry(com.aiops.team.TeamApprovalController.AiTriggerRequest.class, "autoApprove"),
        Map.entry(com.aiops.team.TeamApprovalController.AiPolicyRequest.class, "enabled evaluationMode actionMode scheduleCron activeHours maxAutoRisk policyPrompt allowPatterns blockPatterns allowedHostIds autoApproveVmQuota vmQuotaRules notifyOnAutoApprove notifyOnEscalate"),
        Map.entry(com.aiops.collaboration.CollaborationController.UnlockRequest.class, "resourceType resourceId"),
        Map.entry(com.aiops.user.UserController.UpdateProfileRequest.class, "nickname"),
        Map.entry(com.aiops.host.HostController.FingerprintRequest.class, "hostKeyFp observedFp hostKeyType expectedHost expectedPort"),
        Map.entry(com.aiops.memory.MemoryController.FaultToggleRequest.class, "enabled"),
        Map.entry(com.aiops.memory.MemoryController.ManualFaultRequest.class, "symptom rootCause fixCommand verifyCommand"),
        Map.entry(com.aiops.notice.NoticeController.BroadcastPayload.class, "title content"),
        Map.entry(com.aiops.agent.AgentController.RenameRequest.class, "title")
    );

    @Test void requestNamesTypesAndNullabilitySurviveRoundTrip() throws Exception {
        var mapper = new ObjectMapper();
        for (var spec : EXPECTED.entrySet()) {
            var type = spec.getKey();
            for (long id : new long[]{1, 128, 9007199254740993L, Long.MAX_VALUE}) {
                var body = new LinkedHashMap<String, Object>();
                for (String name : spec.getValue().split(" ")) {
                    Class<?> field = type.getDeclaredField(name).getType();
                    Object value = field == Integer.class ? 2222
                        : field == Long.class ? id
                        : field == Boolean.class ? id % 2 == 0
                        : field == List.class ? List.of(id, 2L)
                        : field.isEnum() ? field.getEnumConstants()[0].toString() : "测试-" + name;
                    body.put(name, value);
                }
                var json = mapper.writeValueAsString(body);
                var result = mapper.readValue(json, type);
                assertEquals(mapper.readTree(json), mapper.readTree(mapper.writeValueAsString(result)), type.getName());
                var blank = mapper.readValue("{}", type);
                assertEquals(spec.getValue().split(" ").length, mapper.valueToTree(blank).size());
            }
        }
    }

    @Test void legacyFingerprintRequestStillAcceptsThreeFields() throws Exception {
        var request = new ObjectMapper().readValue("""
            {"hostKeyFp":"fp","observedFp":"fp","hostKeyType":"ssh-ed25519"}
            """, com.aiops.host.HostController.FingerprintRequest.class);
        assertEquals("fp", request.hostKeyFp());
        assertNull(request.expectedHost());
        assertNull(request.expectedPort());
    }

    @Test void requestValidationStillRejectsMissingAndOversizedFields() throws Exception {
        var mapper = new ObjectMapper();
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (var spec : EXPECTED.entrySet()) {
                var type = spec.getKey();
                var missing = validator.validate(mapper.readValue("{}", type));
                var expected = switch (type.getSimpleName()) {
                    case "CreateTeamRequest", "UpdateRoleRequest", "UpdateProfileRequest", "RenameRequest" -> 1;
                    case "InviteMemberRequest", "UnlockRequest" -> 2;
                    case "SubmitRequest" -> 3;
                    default -> 0;
                };
                assertEquals(expected, missing.size(), type.getName());
                for (var field : type.getDeclaredFields()) {
                    var size = field.getAnnotation(jakarta.validation.constraints.Size.class);
                    if (size == null) continue;
                    for (var n : List.of(size.max() - 1, size.max(), size.max() + 1)) {
                        var errors = validator.validateValue(type, field.getName(), "a".repeat(n));
                        assertEquals(n > size.max(), !errors.isEmpty(), field.getName());
                    }
                }
            }
        }
    }
}
