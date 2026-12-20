package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.security.SecurityService;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Send real HTTPS requests to a loopback fixture with a fresh, disposable certificate. */
class KubeTransportTest {
    @Test void requiresTrustedTlsAndNeverForwardsTheBearerOnRedirect(@TempDir Path dir) throws Exception {
        var loopback=InetAddress.getByName("127.0.0.1");
        assertThrows(BizException.class,()->KubeApi.addresses(loopback.getHostAddress()));
        Path store=dir.resolve("fixture.p12");
        Path tool=Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name").startsWith("Windows")?"keytool.exe":"keytool");
        var generate=new ProcessBuilder(tool.toString(),"-genkeypair","-alias","fixture","-keyalg","EC",
            "-keystore",store.toString(),"-storetype","PKCS12","-storepass","fixture-password",
            "-dname","CN=localhost","-ext","SAN=dns:localhost","-ext","BC=ca:true","-validity","1")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(generate.waitFor(20,TimeUnit.SECONDS));
            assertEquals(0,generate.exitValue());
        } finally { generate.destroyForcibly(); }
        var keys=KeyStore.getInstance("PKCS12");
        try(var input=Files.newInputStream(store)){keys.load(input,"fixture-password".toCharArray());}
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys,"fixture-password".toCharArray());
        var tls=SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(),null,null);
        var server=HttpsServer.create(new InetSocketAddress(loopback,0),0);
        var auth=new AtomicReference<String>();var reads=new AtomicInteger();
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/resource",exchange->{
            reads.incrementAndGet();auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response="{\"kind\":\"PodList\",\"items\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,response.length);
            try(var out=exchange.getResponseBody()){out.write(response);}
        });
        server.createContext("/redirect",exchange->{
            exchange.getResponseHeaders().add("Location","/resource");
            exchange.sendResponseHeaders(302,-1);exchange.close();
        });
        server.start();
        try(var local=mockStatic(KubeApi.class,call->{
            if(call.getMethod().getName().equals("addresses")&&"localhost".equals(call.getArgument(0)))return new InetAddress[]{loopback};
            return call.callRealMethod();
        })){
            var c=new KubeStore.Cluster();c.endpoint="https://localhost:"+server.getAddress().getPort();c.tokenEnc="encrypted-fixture";
            var crypto=mock(SecurityService.class);when(crypto.decrypt(c.tokenEnc)).thenReturn("fixture-token");
            var client=new KubeApi(new ObjectMapper(),crypto);
            assertEquals(502,assertThrows(BizException.class,()->client.get(c,"/resource")).getCode());
            assertNull(auth.get());
            c.caPem="-----BEGIN CERTIFICATE-----\n"+Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(keys.getCertificate("fixture").getEncoded())+"\n-----END CERTIFICATE-----";
            assertTrue(client.get(c,"/resource").path("items").isArray());
            assertEquals("Bearer fixture-token",auth.get());
            assertThrows(BizException.class,()->client.get(c,"/redirect"));
            assertEquals(1,reads.get());
        }finally{server.stop(0);}
    }
}
