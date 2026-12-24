package cn.oleda.find.resources;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PublicResourceConnectionTest {
    @Test void inheritedHttpsProxyIsUsedWithoutChangingJvmOrLauncherSettings() {
        var proxy=PublicResourceConnection.environmentProxy(URI.create("https://github.com/a/b"),
                Map.of("HTTPS_PROXY","http://127.0.0.1:7897"));
        assertNotNull(proxy);assertEquals(Proxy.Type.HTTP,proxy.type());
        var address=(InetSocketAddress)proxy.address();assertEquals("127.0.0.1",address.getHostString());assertEquals(7897,address.getPort());
    }
    @Test void allProxyAndLowercaseEnvironmentNamesAreSupported() {
        var proxy=PublicResourceConnection.environmentProxy(URI.create("https://example.com/file"),Map.of("all_proxy","socks5://127.0.0.1:1080"));
        assertEquals(Proxy.Type.SOCKS,proxy.type());assertEquals(1080,((InetSocketAddress)proxy.address()).getPort());
        assertNotNull(PublicResourceConnection.environmentProxy(URI.create("https://example.com/file"),Map.of("https_proxy","http://proxy.example")));
    }
    @Test void noProxyHonorsExactDomainSuffixPortsAndWildcard() {
        var env=new HashMap<String,String>();env.put("HTTPS_PROXY","http://127.0.0.1:7897");
        for(String rule:List.of("example.com",".example.com","example.com:443","*")) {
            env.put("NO_PROXY",rule);assertNull(PublicResourceConnection.environmentProxy(URI.create("https://example.com/file"),env));
        }
        env.put("NO_PROXY","example.com");assertNull(PublicResourceConnection.environmentProxy(URI.create("https://sub.example.com/file"),env));
        assertNotNull(PublicResourceConnection.environmentProxy(URI.create("https://notexample.com/file"),env));
        env.put("NO_PROXY","example.com:80");assertNotNull(PublicResourceConnection.environmentProxy(URI.create("https://example.com/file"),env));
    }
    @Test void unsafeUnsupportedAndCredentialBearingProxyValuesAreIgnored() {
        for(String value:List.of("bad value","https://proxy.example:443","http://user:secret@proxy.example:80","http://proxy.example/path","http://proxy.example:0","http://proxy.example:99999")) {
            assertNull(PublicResourceConnection.environmentProxy(URI.create("https://example.com/file"),Map.of("HTTPS_PROXY",value)),value);
        }
    }
    @Test void httpProxyDoesNotLeakIntoHttpsRequests() {
        assertNull(PublicResourceConnection.environmentProxy(URI.create("https://example.com/file"),Map.of("HTTP_PROXY","http://127.0.0.1:7897")));
    }
    @Test void existingJavaProxySelectionTakesPrecedence() {
        var configured=new Proxy(Proxy.Type.HTTP,InetSocketAddress.createUnresolved("java-proxy.example",8888));
        assertSame(configured,PublicResourceConnection.chooseProxy(URI.create("https://example.com/file"),List.of(configured),Map.of("HTTPS_PROXY","http://127.0.0.1:7897")));
        assertNull(PublicResourceConnection.chooseProxy(URI.create("https://example.com/file"),List.of(Proxy.NO_PROXY),Map.of()));
    }
    @Test void explicitInheritedProxyCarriesActualRequestWithoutResolvingResourceHost() throws Exception {
        var calls=new AtomicInteger();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            calls.incrementAndGet();assertEquals("http://resource.invalid/package",exchange.getRequestURI().toString());
            byte[] body="verified-response".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });server.start();
        try {
            URI uri=URI.create("http://resource.invalid/package");
            var proxy=PublicResourceConnection.chooseProxy(uri,List.of(Proxy.NO_PROXY),Map.of("HTTP_PROXY","http://127.0.0.1:"+server.getAddress().getPort()));
            var connection=PublicResourceConnection.open(uri,proxy);connection.setConnectTimeout(1000);connection.setReadTimeout(1000);
            try(var input=connection.getInputStream()){assertEquals("verified-response",new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));}
            finally{connection.disconnect();}
            assertEquals(1,calls.get());
        }finally{server.stop(0);}
    }
}
