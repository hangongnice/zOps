package com.aiops.agent;

import com.aiops.repo.SessionRepositories;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionEventCancellationTest {
    @Test
    void cancellationIsPersistedForHistoryReplay() {
        var repo = mock(SessionRepositories.SessionEventRepo.class);
        var mapper = new ObjectMapper();
        new SessionEventService(repo, mapper).capture(9L, new AgentEvent.Cancelled("已停止"));
        var event = ArgumentCaptor.forClass(SessionEvent.class);
        verify(repo).saveAndFlush(event.capture());
        assertEquals("Cancelled", event.getValue().getEventType());
        assertEquals("已停止", mapper.readTree(event.getValue().getPayload()).path("message").asText());
    }
}
