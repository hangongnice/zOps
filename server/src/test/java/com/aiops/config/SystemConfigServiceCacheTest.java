package com.aiops.config;

import com.aiops.repo.NoticeRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SystemConfigServiceCacheTest {
    private static SysConfig row(String value) {
        SysConfig c = new SysConfig();
        c.setKey(SystemConfigService.KEY_REGISTRATION_ENABLED);
        c.setValue(value);
        return c;
    }

    @Test
    void commitDuringLoadCannotPublishThePreviousSetting() throws Exception {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        AtomicReference<String> committed = new AtomicReference<>("true");
        AtomicInteger reads = new AtomicInteger();
        CountDownLatch selectedOldValue = new CountDownLatch(1);
        CountDownLatch finishOldQuery = new CountDownLatch(1);
        when(repo.findAll()).thenAnswer(inv -> {
            SysConfig snapshot = row(committed.get());
            if (reads.incrementAndGet() == 1) {
                selectedOldValue.countDown();
                assertTrue(finishOldQuery.await(5, TimeUnit.SECONDS));
            }
            return List.of(snapshot);
        });
        when(repo.findById(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> {
            SysConfig c = inv.getArgument(0);
            committed.set(c.getValue());
            return c;
        });
        SystemConfigService service = new SystemConfigService(repo);
        CompletableFuture<Boolean> reader = CompletableFuture.supplyAsync(service::registrationEnabled);
        try {
            assertTrue(selectedOldValue.await(5, TimeUnit.SECONDS));
            service.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");
        } finally {
            finishOldQuery.countDown();
        }
        assertFalse(reader.get(5, TimeUnit.SECONDS));
        assertFalse(service.registrationEnabled(), "更新前启动的查询不能重新缓存旧开关");
        assertEquals(2, reads.get());
    }

    @Test
    void outerTransactionSnapshotIsNeverPublishedToOtherRequests() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenReturn(List.of(row("true")), List.of(row("false")));
        SystemConfigService service = new SystemConfigService(repo);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertTrue(service.registrationEnabled());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        assertFalse(service.registrationEnabled(), "外层旧事务的读结果不能污染共享缓存");
        assertFalse(service.registrationEnabled());
        verify(repo, times(2)).findAll();
    }

    @Test
    void settingsRemainCachedUntilCommitAndReloadAfterCommit() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenReturn(List.of(row("true")), List.of(row("false")));
        when(repo.findById(anyString())).thenReturn(Optional.empty());
        SystemConfigService service = new SystemConfigService(repo);
        assertTrue(service.registrationEnabled());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.set(SystemConfigService.KEY_REGISTRATION_ENABLED, "false");
            assertTrue(service.registrationEnabled(), "事务提交前不能清掉已提交配置的缓存");
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());
            assertFalse(service.registrationEnabled());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void terminalDurationChangesArePublishedOnlyAfterCommit() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        when(repo.findById(anyString())).thenReturn(Optional.empty());
        SystemConfigService service = new SystemConfigService(repo, null, events);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.set(SystemConfigService.KEY_FORTRESS_SESSION_MAX_MINUTES, "1");
            verifyNoInteractions(events);
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());
            verify(events).publishEvent(new SystemConfigService.TerminalDurationChanged());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        service.set(SystemConfigService.KEY_FORTRESS_ALLOWED_HOURS, "8-20");
        verifyNoMoreInteractions(events);
    }

    @Test
    void failedLoadIsNotCachedAsPermissiveDefaults() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenThrow(new IllegalStateException("database unavailable"))
            .thenReturn(List.of(row("false")));
        SystemConfigService service = new SystemConfigService(repo);
        assertThrows(IllegalStateException.class, service::registrationEnabled);
        assertFalse(service.registrationEnabled());
        verify(repo, times(2)).findAll();
    }
}
