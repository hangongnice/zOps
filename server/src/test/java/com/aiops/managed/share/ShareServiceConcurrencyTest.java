package com.aiops.managed.share;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ShareServiceConcurrencyTest {
    @Test void concurrentCreatesNeverSilentlyLoseTheOtherShare() throws Exception {
        ManagedExecutor exec = mock(ManagedExecutor.class);
        FileShareRepo repo = mock(FileShareRepo.class);
        ShareService service = new ShareService(exec, repo);
        Host host = new Host(); host.setId(7L); host.setName("fictional-host");
        when(exec.require(anyLong(), anyString())).thenReturn(host);
        String initial = "[global]\n   workgroup = WORKGROUP\n";
        var remoteFile = new AtomicReference<>(initial);
        var readers = new CountDownLatch(2);
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenAnswer(call -> {
            String command = call.getArgument(4);
            if (command.contains("command -v smbd")) return "/usr/sbin/smbd\n";
            if (command.equals("cat /etc/samba/smb.conf 2>/dev/null || true")) {
                String snapshot = remoteFile.get();
                readers.countDown();
                assertTrue(readers.await(8, TimeUnit.SECONDS));
                return snapshot;
            }
            return "";
        });
        var payload = Pattern.compile("printf '%s' '([A-Za-z0-9+/=]*)' \\| base64 -d");
        var expectedHash = Pattern.compile("expected='([a-f0-9]{64})'");
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString())).thenAnswer(call -> {
            String command = call.getArgument(4);
            synchronized (remoteFile) {
                var expected = expectedHash.matcher(command);
                if (expected.find() && !expected.group(1).equals(sha256(remoteFile.get()))) {
                    throw new BizException(500, "@@CONFLICT");
                }
                var match = payload.matcher(command);
                assertTrue(match.find(), "未找到托管区块");
                String block = new String(Base64.getDecoder().decode(match.group(1)), StandardCharsets.UTF_8);
                remoteFile.set(initial + block);
                return "@@OK";
            }
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> create(service, "alpha"));
            var second = pool.submit(() -> create(service, "beta"));
            int a = first.get(12, TimeUnit.SECONDS), b = second.get(12, TimeUnit.SECONDS);
            assertTrue((a == 200 || a == 409) && (b == 200 || b == 409));
            assertTrue(a == 200 || b == 200);
            if (a == 200 && b == 200) {
                assertTrue(remoteFile.get().contains("[alpha]") && remoteFile.get().contains("[beta]"),
                    "两次都显示成功时，不能丢掉其中一个共享");
            }
            verify(repo, times((a == 200 ? 1 : 0) + (b == 200 ? 1 : 0))).save(any());
        }
    }

    @Test void lockAndRollbackFailuresDoNotCreateDatabaseRecords() {
        String[][] cases = {
            {"@@LOCK_MISSING", "503", "flock"},
            {"@@LOCK_BUSY", "409", "正在修改"},
            {"@@CONFLICT", "409", "刷新"},
            {"@@UNBALANCED", "500", "不成对"},
            {"@@TEST_FAIL", "500", "已自动回滚"},
            {"@@ROLLBACK_FAILED", "500", "回滚失败"}
        };
        for (String[] item : cases) {
            ManagedExecutor exec = mock(ManagedExecutor.class);
            FileShareRepo repo = mock(FileShareRepo.class);
            Host host = new Host(); host.setId(7L); host.setName("fictional-host");
            when(exec.require(anyLong(), anyString())).thenReturn(host);
            when(exec.read(any(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> ((String) call.getArgument(4)).contains("command -v smbd")
                    ? "/usr/sbin/smbd\n" : "[global]\n");
            when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new BizException(500, item[0]));
            BizException error = assertThrows(BizException.class, () -> new ShareService(exec, repo)
                .createEntry(7L, "fictional-user", ShareKind.SMB,
                    new ShareModels.Form("alpha", "/srv/alpha", true, "", null)));
            assertEquals(Integer.parseInt(item[1]), error.getCode());
            assertTrue(error.getMessage().contains(item[2]));
            verify(repo, never()).save(any());
        }
    }

    private static int create(ShareService service, String name) {
        try {
            service.createEntry(7L, "fictional-user", ShareKind.SMB,
                new ShareModels.Form(name, "/srv/" + name, true, "", null));
            return 200;
        } catch (BizException e) {
            return e.getCode();
        }
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
