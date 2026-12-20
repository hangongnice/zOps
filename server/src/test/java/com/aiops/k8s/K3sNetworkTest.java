package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class K3sNetworkTest {
    private K3sNode node(long id, String address, String external) {
        var n = new K3sNode();
        n.hostId=id; n.nodeName="node-"+id; n.fingerprint="pinned";
        n.address=address; n.externalAddress=external; n.interfaceName="ens3";
        return n;
    }
    private K3sJob job(String mode) {
        var j = new K3sJob();
        j.id="test"; j.networkVersion=2; j.networkMode=mode; j.controllerId=1L;
        return j;
    }

    @Test void detectsInterfacesWithoutTrustingDefaultRouteOrEgress() {
        var result=K3sNetworkDiscovery.parse(1,"""
            META SUPPORTED ens3
            IP docker0 172.17.0.1/16 1 1500 BRIDGE
            IP ens3 10.20.0.11/24 1 1500 LAN
            IP wg0 10.90.0.1/24 1 1420 VPN
            IP tailscale0 100.88.0.1/32 1 1500 VPN
            IP eno2 10.1.2.3/24 0 1500 LAN
            END
            """,null);
        assertThat(result.externalAddress()).isNull();
        assertThat(result.interfaces().stream().filter(K3sNetworkDiscovery.Nic::usable).map(K3sNetworkDiscovery.Nic::name))
            .containsExactly("ens3","wg0");
        assertThat(result.warnings()).hasSize(1);
        assertThatThrownBy(() -> K3sNetworkDiscovery.parse(1,"META SUPPORTED eth0\n",null)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> K3sNetworkDiscovery.parse(1,"META UNKNOWN eth0\nIP eth0;x 10.0.0.1/24 1 1500 LAN\nEND",null))
            .isInstanceOf(BizException.class);
    }

    @Test void routeMismatchStopsNetworkValidationAndOnlyUsesBoundReadScripts() throws Exception {
        var executor=mock(ManagedExecutor.class);
        var discovery=new K3sNetworkDiscovery(executor,"");
        var h=new Host(); h.setId(1L); h.setHostKeyFp("pinned");
        var n=node(1,"10.20.0.11",null);
        var peers=List.of(n,node(2,"10.20.0.12",null));
        when(executor.runReadScript(eq(1L),eq("owner"),eq("pinned"),isNull(),anyString(),anyString(),any(),eq(15)))
            .thenReturn("META SUPPORTED ens3\nIP ens3 10.20.0.11/24 1 1500 LAN\nEND","WRONG_ROUTE");
        assertThatThrownBy(() -> discovery.verify(h,job("PRIVATE"),n,peers,"owner")).hasMessageContaining("路由");
        verify(executor,times(2)).runReadScript(eq(1L),eq("owner"),eq("pinned"),isNull(),anyString(),anyString(),any(),eq(15));
        verifyNoMoreInteractions(executor);
    }

    @Test void fixedTemplatesUseTrustedEntryAndKeepOldReceipts() throws Exception {
        var executor=mock(ManagedExecutor.class);
        var crypto=mock(com.aiops.security.SecurityService.class);
        var remote=new K3sRemote(executor,crypto,new K3sNetworkDiscovery(executor,""));
        var h=new Host(); h.setId(1L); h.setHostKeyFp("pinned");
        when(executor.require(1L,"owner")).thenReturn(h);
        when(executor.read(eq(h),eq("owner"),anyString(),anyString(),anyString())).thenReturn("a".repeat(64));
        when(crypto.decrypt("encrypted")).thenReturn("test-value");
        var j=job("PUBLIC_WG"); j.version=K3sRemote.VERSION; j.agentSecret="encrypted";
        var master=node(1,"10.0.0.1","11.12.13.14");
        var agent=node(2,"10.0.0.2","11.12.13.15");
        K3sNetwork.configure(j,List.of(master,agent));
        when(executor.runAdminScript(eq(2L),eq("owner"),eq("pinned"),isNull(),anyString(),anyString(),any(),eq(270)))
            .thenAnswer(call -> {
                String script = new String((byte[])call.getArgument(6),java.nio.charset.StandardCharsets.UTF_8);
                assertThat(script).contains("https://11.12.13.14:6443","test AGENT node-2 10.0.0.2 v2 ",
                    "flannel-backend: wireguard-native","node-external-ip","--cacert","--check --status");
                return "STARTED";
            });
        remote.install(j,agent,master,"owner");
        j.joinEndpoint="https://unverified.invalid";
        assertThatThrownBy(() -> remote.install(j,agent,master,"owner")).hasMessageContaining("入口");
    }

    @Test void directPublicMappedAndVpnHaveDistinctEndpointRules() {
        for (String mode:K3sNetwork.MODES) {
            boolean wg=mode.equals("PUBLIC_WG");
            for (boolean nat:List.of(false,true)) {
                var j=job(mode);
                var n=node(1, wg && !nat ? "11.12.13.14":"10.20.0.11",wg?"11.12.13.14":null);
                String nic=mode.equals("VPN")?"VPN":"LAN";
                var inv=K3sNetworkDiscovery.parse(1,"META SUPPORTED ens3\nIP ens3 "+n.address+"/24 1 1500 "+nic+"\nEND",wg && nat?n.externalAddress:null);
                K3sNetwork.validate(j,n);
                K3sNetworkDiscovery.checkInventory(j,n,inv);
                K3sNetwork.configure(j,List.of(n));
                assertThat(j.joinEndpoint).isEqualTo(wg ? "https://11.12.13.14:6443":"https://10.20.0.11:6443");
                assertThat(j.tlsSans.split(",")).hasSize(wg && nat?2:1);
                var receipt=K3sNetwork.receipt(j,n);
                n.interfaceName="eth2";
                assertThat(K3sNetwork.receipt(j,n)).isNotEqualTo(receipt);
                j.networkVersion=null;
                assertThat(K3sNetwork.receipt(j,n)).isEqualTo("test SERVER node-1 "+n.address);
            }
        }
    }

    @Test void rejectsUnknownWireguardSharedNatAndForgedMapping() throws Exception {
        Host h = new Host(); h.setId(1L); h.setHostKeyFp("pinned");
        var d = new K3sNetworkDiscovery(mock(ManagedExecutor.class),"1@pinned=11.12.13.14");
        assertThat(d.mapping(h)).isEqualTo("11.12.13.14");
        h.setHostKeyFp("changed");
        assertThat(d.mapping(h)).isNull();
        var j=job("PUBLIC_WG");
        var n=node(1,"10.20.0.11","11.12.13.14");
        var collision=node(2,"10.20.0.12","11.12.13.14");
        assertThatThrownBy(() -> K3sNetwork.configure(j,List.of(n,collision))).hasMessageContaining("共用出口");
        var raw="META SUPPORTED ens3\nIP ens3 10.20.0.11/24 1 1500 LAN\nEND";
        for (var inv:List.of(K3sNetworkDiscovery.parse(1,raw,null),
            K3sNetworkDiscovery.parse(1,raw,"11.12.13.15"),
            K3sNetworkDiscovery.parse(1,raw.replace("SUPPORTED","UNKNOWN"),"11.12.13.14"),
            K3sNetworkDiscovery.parse(1,raw.replace("END","CONFLICT 10.42.0.0/16\nEND"),"11.12.13.14"))) {
            assertThatThrownBy(() -> K3sNetworkDiscovery.checkInventory(j,n,inv)).isInstanceOf(BizException.class);
        }
        for (String value:List.of("localhost","10.0.0.1","169.254.1.1","100.88.2.2","192.0.2.1","0.0.0.0"))
            assertThat(K3sNetworkDiscovery.publicIp(value)).isFalse();
        assertThatThrownBy(() -> K3sNetwork.validate(job("PRIVATE"),node(1,"11.12.13.14",null))).hasMessageContaining("私网");
    }
}
