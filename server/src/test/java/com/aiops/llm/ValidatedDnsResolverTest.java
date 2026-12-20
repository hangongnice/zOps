package com.aiops.llm;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValidatedDnsResolverTest {
    @Test
    void resolverRejectsBlockedAddressesAtConnectionTime() {
        var resolver = new ValidatedDnsResolver(false);
        assertThrows(UnknownHostException.class, () -> resolver.resolve("127.0.0.1"));
        assertThrows(UnknownHostException.class, () -> resolver.resolve("169.254.169.254"));
    }

    @Test
    void developmentCanConnectToExplicitLoopback() throws Exception {
        InetAddress[] addresses = new ValidatedDnsResolver(true).resolve("127.0.0.1");
        assertEquals(1, addresses.length);
        assertTrue(addresses[0].isLoopbackAddress());
    }
}
