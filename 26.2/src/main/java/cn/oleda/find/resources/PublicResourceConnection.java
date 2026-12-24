package cn.oleda.find.resources;

import java.io.IOException;
import java.net.*;
import java.util.*;

/** Honors existing network configuration for public assets without changing any JVM or launcher setting. */
final class PublicResourceConnection {
    private PublicResourceConnection() {}

    static HttpURLConnection open(URI uri) throws IOException {
        ProxySelector selector=ProxySelector.getDefault();
        List<Proxy> selected=selector==null?List.of():selector.select(uri);
        // Keep Java's configured proxy selection and failover behavior intact.
        if(selected!=null&&selected.stream().anyMatch(p->p!=null&&p.type()!=Proxy.Type.DIRECT))
            return (HttpURLConnection)uri.toURL().openConnection();
        return open(uri,environmentProxy(uri,System.getenv()));
    }

    static HttpURLConnection open(URI uri,Proxy proxy) throws IOException {
        return (HttpURLConnection)(proxy==null?uri.toURL().openConnection():uri.toURL().openConnection(proxy));
    }

    static Proxy chooseProxy(URI uri,List<Proxy> selected,Map<String,String> environment) {
        if(selected!=null)for(Proxy proxy:selected)if(proxy!=null&&proxy.type()!=Proxy.Type.DIRECT)return proxy;
        return environmentProxy(uri,environment);
    }

    static Proxy environmentProxy(URI uri,Map<String,String> environment) {
        if(bypass(uri,value(environment,"NO_PROXY")))return null;
        String setting=value(environment,"https".equalsIgnoreCase(uri.getScheme())?"HTTPS_PROXY":"HTTP_PROXY");
        if(setting.isBlank())setting=value(environment,"ALL_PROXY");
        if(setting.isBlank())return null;
        try {
            URI configured=URI.create(setting.trim());
            if(configured.getHost()==null||configured.getRawUserInfo()!=null||configured.getRawQuery()!=null
                    ||configured.getRawFragment()!=null||configured.getRawPath()!=null&&!configured.getRawPath().isEmpty()
                    &&!configured.getRawPath().equals("/"))return null;
            String scheme=configured.getScheme();
            boolean http="http".equalsIgnoreCase(scheme),socks="socks5".equalsIgnoreCase(scheme)||"socks".equalsIgnoreCase(scheme);
            if(!http&&!socks)return null;
            int port=configured.getPort()==-1?(http?80:1080):configured.getPort();
            if(port<1||port>65535)return null;
            return new Proxy(http?Proxy.Type.HTTP:Proxy.Type.SOCKS,InetSocketAddress.createUnresolved(configured.getHost(),port));
        }catch(IllegalArgumentException ignored){return null;}
    }

    private static String value(Map<String,String> environment,String name) {
        String value=environment.get(name);
        return value==null?environment.getOrDefault(name.toLowerCase(Locale.ROOT),""):value;
    }

    private static boolean bypass(URI uri,String rules) {
        String host=uri.getHost();if(host==null)return false;
        host=host.toLowerCase(Locale.ROOT);
        int port=uri.getPort()==-1?("https".equalsIgnoreCase(uri.getScheme())?443:80):uri.getPort();
        for(String entry:rules.split(",")) {
            String rule=entry.trim().toLowerCase(Locale.ROOT);if(rule.equals("*"))return true;
            int colon=rule.lastIndexOf(':');
            if(colon>0&&rule.indexOf(':')==colon) {
                try{if(Integer.parseInt(rule.substring(colon+1))!=port)continue;rule=rule.substring(0,colon);}
                catch(NumberFormatException ignored){continue;}
            }
            if(rule.startsWith("."))rule=rule.substring(1);
            if(!rule.isBlank()&&(host.equals(rule)||host.endsWith("."+rule)))return true;
        }
        return false;
    }
}
