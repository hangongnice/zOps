package com.aiops.llm;

import com.aiops.common.BizException;
import com.aiops.host.HostAddressGuard;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.apache.hc.client5.http.DnsResolver;

/** Resolves once at connection time and passes the verified addresses to the socket connector. */
final class ValidatedDnsResolver implements DnsResolver {
    private final boolean allowInsecure;
    ValidatedDnsResolver(boolean allowInsecure) { this.allowInsecure = allowInsecure; }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        try {
            return HostAddressGuard.validateLlmAddresses(host, addresses, allowInsecure);
        } catch (BizException e) {
            UnknownHostException denied = new UnknownHostException(e.getMessage());
            denied.initCause(e);
            throw denied;
        }
    }

    @Override
    public String resolveCanonicalHostname(String host) { return host; }
}
