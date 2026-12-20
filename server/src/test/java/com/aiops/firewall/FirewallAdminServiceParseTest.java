package com.aiops.firewall;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 解析 iptables 输出：序号、spec、归属标记只要有一样算错，
 * 删除就会要么删错规则、要么把系统规则当成自己的删掉。
 */
class FirewallAdminServiceParseTest {

    private final FirewallAdminService service = new FirewallAdminService(
        mock(HostService.class), mock(SshExecutor.class), mock(SshReadGate.class),
        mock(AuditQueryService.class), mock(com.aiops.managed.ManagedExecutor.class));

    private static Host host() {
        Host h = new Host();
        h.setId(5L);
        h.setName("云靶机");
        return h;
    }

    @Test
    void deleteRequiresSameRuleAndRevisionAndVerifiesTheResult() {
        Host h = host();
        HostService hosts = mock(HostService.class);
        SshExecutor ssh = mock(SshExecutor.class);
        var writer = spy(new FirewallAdminService(hosts, ssh, mock(SshReadGate.class),
            mock(AuditQueryService.class), mock(com.aiops.managed.ManagedExecutor.class)));
        when(hosts.require(h.getId())).thenReturn(h);
        when(hosts.decryptPassword(h)).thenReturn("fixture");
        String prefix = "@@TOOLS\n/sbin/iptables\n@@UFW\n@@INPUT\n-P INPUT ACCEPT\n";
        String rule = "-p tcp --dport 8080 -m comment --comment aiops-managed -j ACCEPT";
        String suffix = "\n@@NAT_PRE\n@@NAT_POST\n@@FWD\n@@DUSER\n@@DPORTS\n@@ICMP\n0\n@@END";
        var displayed = writer.parse(h, prefix + "-A INPUT " + rule + suffix);
        var shifted = writer.parse(h, prefix + "-A INPUT -i lo -j ACCEPT\n-A INPUT " + rule + suffix);
        doReturn(shifted).when(writer).state(h.getId(), "user");
        assertEquals(409, assertThrows(BizException.class,
            () -> writer.deleteRule(h.getId(), "user", 1, displayed.revision(), rule)).getCode());
        assertEquals(409, assertThrows(BizException.class,
            () -> writer.deleteRule(h.getId(), "user", 1, shifted.revision(), rule)).getCode());
        verifyNoInteractions(ssh);
        doReturn(displayed).when(writer).state(h.getId(), "user");
        when(ssh.exec(any(), anyString(), anyString(), anyInt()))
            .thenReturn(new SshExecutor.SshExecResult(0, "", "", 1, false, null));
        assertEquals(409, assertThrows(BizException.class,
            () -> writer.deleteRule(h.getId(), "user", 1, displayed.revision(), rule)).getCode());
        doReturn(displayed, writer.parse(h, prefix + suffix)).when(writer).state(h.getId(), "user");
        assertTrue(writer.deleteRule(h.getId(), "user", 1, displayed.revision(), rule).rules().isEmpty());
    }

    @Test
    void parsesRulesAndKeepsSpecForDeletion() {
        String raw = String.join("\n",
            "@@TOOLS", "/usr/sbin/iptables", "",
            "@@UFW", "",
            "@@INPUT",
            "-P INPUT ACCEPT",
            "-A INPUT -i lo -j ACCEPT",
            "-A INPUT -p tcp -m tcp --dport 22 -j ACCEPT",
            "-A INPUT -p tcp -m tcp --dport 8080 -m comment --comment aiops-managed -j ACCEPT",
            "",
            "@@ICMP", "0", "");

        FirewallModels.State st = service.parse(host(), raw);

        assertEquals("iptables", st.engine());
        assertTrue(st.available());
        assertEquals("ACCEPT", st.policy());
        assertEquals(3, st.rules().size());

        FirewallModels.Rule first = st.rules().get(0);
        assertEquals(1, first.num());
        assertFalse(first.managed());
        assertEquals("-i lo -j ACCEPT", first.spec());

        FirewallModels.Rule ssh = st.rules().get(1);
        assertEquals(2, ssh.num());
        assertEquals("tcp", ssh.protocol());
        assertEquals("22", ssh.port());
        assertFalse(ssh.managed());

        FirewallModels.Rule managed = st.rules().get(2);
        assertEquals(3, managed.num());
        assertTrue(managed.managed());
        assertEquals("8080", managed.port());
        assertEquals("-p tcp -m tcp --dport 8080 -m comment --comment aiops-managed -j ACCEPT",
            managed.spec());

        assertFalse(st.icmpDisabled());
    }

    @Test
    void readsIcmpFlagAndUfwState() {
        String raw = String.join("\n",
            "@@TOOLS", "/usr/sbin/ufw", "/usr/sbin/iptables", "",
            "@@UFW", "Status: active", "",
            "@@INPUT", "-P INPUT DROP", "",
            "@@ICMP", "1", "");

        FirewallModels.State st = service.parse(host(), raw);

        assertTrue(st.ufwActive());
        assertTrue(st.icmpDisabled());
        assertEquals("DROP", st.policy());
        assertTrue(st.note().contains("ufw"));
        assertTrue(st.rules().isEmpty());
    }

    @Test
    void reportsMissingIptablesInsteadOfPretendingItIsEmpty() {
        String raw = String.join("\n", "@@TOOLS", "", "@@UFW", "", "@@INPUT", "", "@@ICMP", "unknown", "");

        FirewallModels.State st = service.parse(host(), raw);

        assertEquals("none", st.engine());
        assertFalse(st.available());
        assertTrue(st.note().contains("iptables"));
    }

    @Test
    void parsesPortForwardsAndIgnoresForeignNatRules() {
        String raw = String.join("\n",
            "@@TOOLS", "/usr/sbin/iptables", "",
            "@@UFW", "",
            "@@INPUT", "-P INPUT ACCEPT", "",
            "@@NAT_PRE",
            "-A PREROUTING -d 1.2.3.4/32 -p tcp -m tcp --dport 8080 -m comment --comment aiops-fwd -j DNAT --to-destination 192.168.1.10:80",
            "-A PREROUTING -p tcp --dport 9999 -j DNAT --to-destination 10.0.0.2:22",
            "",
            "@@NAT_POST",
            "-A POSTROUTING -d 192.168.1.10/32 -p tcp -m tcp --dport 80 -m comment --comment aiops-fwd -j MASQUERADE",
            "",
            "@@FWD", "1", "",
            "@@DUSER", "",
            "@@DPORTS", "",
            "@@ICMP", "0", "");

        FirewallModels.State st = service.parse(host(), raw);

        assertEquals(1, st.forwards().size(), "只认带 aiops-fwd 标记的 DNAT");
        FirewallModels.Forward f = st.forwards().get(0);
        assertEquals(8080, f.srcPort());
        assertEquals("tcp", f.protocol());
        assertEquals("192.168.1.10", f.destIp());
        assertEquals(80, f.destPort());
        assertTrue(f.preSpec().contains("--to-destination"));
        assertTrue(f.postSpec().contains("MASQUERADE"));
        assertTrue(st.ipForward());
    }

    @Test void validatesAddressAndMask() {
        assertTrue(FirewallAdminService.validAddress("192.0.2.1/24", true));
        assertFalse(FirewallAdminService.validAddress("192.0.2.1/33", true));
        assertFalse(FirewallAdminService.validAddress("256.0.1.2", false));
        assertFalse(FirewallAdminService.validAddress("127.0.0.1", false));
    }
}
