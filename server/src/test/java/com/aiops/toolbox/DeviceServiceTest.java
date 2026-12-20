package com.aiops.toolbox;

import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/** 单次校时必须经过受控写通道，失败不冒充成功。 */
class DeviceServiceTest {
    private final ManagedExecutor managed = mock(ManagedExecutor.class);
    private final HostService hosts = mock(HostService.class);
    private final SystemConfigService settings = mock(SystemConfigService.class);
    private final DeviceService service = new DeviceService(hosts, null, null,
        mock(com.aiops.audit.AuditQueryService.class), managed, settings);

    @Test
    void syncTimeUsesManagedWriteAndReturnsActualTime() {
        when(managed.write(1L, "owner", "单次时间同步", CommandAudit.SOURCE_TOOLBOX,
            DeviceService.SYNC_TIME_COMMAND, 25)).thenReturn("2026-11-16 12:00:00 CST +0800");

        assertEquals("2026-11-16 12:00:00 CST +0800", service.syncTime(1L, "owner"));
        verify(managed).write(1L, "owner", "单次时间同步", CommandAudit.SOURCE_TOOLBOX,
            DeviceService.SYNC_TIME_COMMAND, 25);
        assertFalse(DeviceService.SYNC_TIME_COMMAND.contains("set-ntp"));
    }

    @Test
    void syncTimePropagatesPermissionAndExecutionFailures() {
        for (int code : new int[]{403, 502}) {
            doThrow(new BizException(code, "校时被拒绝")).when(managed).write(1L, "owner", "单次时间同步",
                CommandAudit.SOURCE_TOOLBOX, DeviceService.SYNC_TIME_COMMAND, 25);
            BizException error = assertThrows(BizException.class, () -> service.syncTime(1L, "owner"));
            assertEquals("校时被拒绝", error.getMessage());
        }
    }

    @Test
    void ntpSourceIsStoredPerHostAndUsedWithoutEnablingAutomaticSync() {
        service.setNtp(1L, "ntp.aliyun.com", "owner");
        verify(managed).assertWritable(1L, "owner");
        verify(settings).set("toolbox.ntp.1", "ntp.aliyun.com");
        when(settings.get("toolbox.ntp.1")).thenReturn("ntp.aliyun.com");
        service.syncTime(1L, "owner");
        verify(managed).write(eq(1L), eq("owner"), eq("单次时间同步"), anyString(),
            endsWith("'ntp.aliyun.com' 2>&1"), eq(25));
    }

    @Test
    void invalidNtpSourceAndSwapSizeNeverReachWriteChannel() {
        for (String server : new String[]{"x;id", "https://pool.ntp.org", "999.1.1.1", "a..b", "pool.ntp.org:123"}) {
            assertThrows(BizException.class, () -> service.setNtp(1L, server, "owner"));
        }
        for (Integer size : new Integer[]{null, -1, 63, 32769}) {
            assertThrows(BizException.class, () -> service.setSwap(1L, size, "owner"));
        }
        verifyNoInteractions(managed, settings);
    }

    @Test
    void fractionalSwapRequestIsRejectedInsteadOfTruncatedByJsonIntegerCoercion() {
        assertThrows(BizException.class, () -> new DeviceController.SwapRequest(new java.math.BigDecimal("64.5")).exactSizeMb());
        assertThrows(BizException.class, () -> new DeviceController.SwapRequest(new java.math.BigDecimal("999999999999")).exactSizeMb());
        assertEquals(64, new DeviceController.SwapRequest(new java.math.BigDecimal("64.0")).exactSizeMb());
    }

    @Test
    void passwordIsSentAsDataAndSavedOnlyAfterRemoteSuccess() {
        Host host = new Host();
        host.setId(1L);
        when(hosts.require(1L)).thenReturn(host);
        service.changePassword(1L, "root", "new-Password$123", "owner");
        verify(hosts).assertCanManageHost(host, "owner");
        verify(managed).writeSensitive(eq(1L), eq("owner"), eq("修改系统密码"), anyString(),
            contains("| chpasswd"), eq(25));
        verify(hosts).rememberChangedPassword(1L, "root", "new-Password$123", "owner");
    }

    @Test
    void failedRemotePasswordChangeDoesNotReplaceSavedCredentials() {
        when(hosts.require(1L)).thenReturn(new Host());
        doThrow(new BizException(500, "chpasswd 失败")).when(managed).writeSensitive(
            eq(1L), anyString(), anyString(), anyString(), anyString(), anyInt());
        assertThrows(BizException.class, () -> service.changePassword(1L, "root", "new-Password123", "owner"));
        verify(hosts, never()).rememberChangedPassword(anyLong(), anyString(), anyString(), anyString());
    }
}
