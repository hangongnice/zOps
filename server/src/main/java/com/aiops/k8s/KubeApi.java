package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.host.HostAddressGuard;
import com.aiops.security.SecurityService;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class KubeApi {
    private static final int MAX_JSON=4*1024*1024;
    static final Pattern LABEL=Pattern.compile("[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?");
    static final Pattern RESOURCE_NAME=Pattern.compile("[a-z0-9](?:[-.a-z0-9]{0,251}[a-z0-9])?");
    static final Pattern ID=Pattern.compile("[a-zA-Z0-9._:-]{1,128}");
    private final ObjectMapper json;
    private final SecurityService crypto;
    public KubeApi(ObjectMapper json, SecurityService crypto){this.json=json;this.crypto=crypto;}

    static String check(String s,Pattern p,String label){
        if(s==null||!p.matcher(s).matches())throw new BizException(400,label+"格式不合法");
        return s;
    }
    static String endpoint(String value){
        try{
            URI u=URI.create(value==null?"":value.trim());
            if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getRawUserInfo()!=null||u.getRawQuery()!=null||
                u.getFragment()!=null||(!u.getRawPath().isEmpty()&&!"/".equals(u.getRawPath()))||u.getPort()==0||u.getPort()>65535)throw new IllegalArgumentException();
            return "https://"+u.getHost().toLowerCase(Locale.ROOT)+(u.getPort()==-1?"":":"+u.getPort());
        }catch(IllegalArgumentException e){throw new BizException(400,"请输入 HTTPS API Server 地址，不包含路径、账号或查询参数");}
    }
    static String path(String kind,String ns,String name){
        if(!List.of("nodes","pods","events","services","jobs","deployments","statefulsets","daemonsets","replicasets","endpointslices","horizontalpodautoscalers").contains(kind))
            throw new BizException(400,"不支持的资源类型");
        String base=switch(kind){
            case "deployments","statefulsets","daemonsets","replicasets" -> "/apis/apps/v1";
            case "jobs" -> "/apis/batch/v1";
            case "endpointslices" -> "/apis/discovery.k8s.io/v1";
            case "horizontalpodautoscalers" -> "/apis/autoscaling/v2";
            default -> "/api/v1";
        };
        if(!kind.equals("nodes"))base+="/namespaces/"+check(ns,LABEL,"命名空间");
        return base+"/"+kind+(name==null?"":"/"+check(name,RESOURCE_NAME,"资源名称"));
    }
    static SSLContext tls(String pem) throws GeneralSecurityException,IOException {
        if(pem==null||pem.isBlank())return SSLContext.getDefault();
        var certs=CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        if(certs.isEmpty()||certs.size()>16)throw new GeneralSecurityException("Invalid CA bundle");
        var store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null,null);int i=0;
        for(var cert:certs){
            if(!(cert instanceof java.security.cert.X509Certificate x)||x.getBasicConstraints()<0)throw new GeneralSecurityException("Not a CA certificate");
            store.setCertificateEntry("ca"+i++,cert);
        }
        var tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());tm.init(store);
        var ctx=SSLContext.getInstance("TLS");ctx.init(null,tm.getTrustManagers(),null);return ctx;
    }
    static InetAddress[] addresses(String host) throws UnknownHostException {
        InetAddress[] resolved=InetAddress.getAllByName(host);
        if(resolved.length==0)throw new UnknownHostException("No address");
        for(var a:resolved)if(HostAddressGuard.isBlocked(a))throw new BizException(400,"API 地址指向不可用于集群接入的保留网段");
        return resolved;
    }
    private JsonNode requestObject(KubeStore.Cluster c,String method,String path,Object body) {
        String response=request(c,method,path,body,MAX_JSON);
        try {
            var value=json.readTree(response);
            if(value!=null&&value.isObject())return value;
        } catch(tools.jackson.core.JacksonException ignored) {
            // A malformed response can contain credentials. Keep its text out of logs and API errors.
        }
        throw new BizException(502,"集群返回的内容不是有效的 Kubernetes 资源，请核对 API 地址");
    }
    JsonNode get(KubeStore.Cluster c,String path){return requestObject(c,"GET",path,null);}
    JsonNode post(KubeStore.Cluster c,String path,Object body){return requestObject(c,"POST",path,body);}
    JsonNode put(KubeStore.Cluster c,String path,Object body){return requestObject(c,"PUT",path,body);}
    String log(KubeStore.Cluster c,String path){return request(c,"GET",path,null,128*1024);}
    private String request(KubeStore.Cluster c,String verb,String path,Object body,int limit){
        var uri=URI.create(endpoint(c.endpoint)+path);
        try{
            final String target=uri.getHost();final InetAddress[] ips=addresses(target);
            var cm=PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(new DnsResolver(){
                public InetAddress[] resolve(String h)throws UnknownHostException{
                    if(!target.equalsIgnoreCase(h))throw new UnknownHostException();return ips.clone();
                }
                public String resolveCanonicalHostname(String h){return h;}
            }).setTlsSocketStrategy(ClientTlsStrategyBuilder.create().setSslContext(tls(c.caPem)).buildClassic())
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5)).setSocketTimeout(Timeout.ofSeconds(12)).build()).build();
            try(var client=HttpClients.custom().setConnectionManager(cm).disableCookieManagement().disableRedirectHandling().disableAutomaticRetries().disableContentCompression().build()){
                var req=new HttpUriRequestBase(verb,uri);
                req.setHeader("Authorization","Bearer "+crypto.decrypt(c.tokenEnc));
                if(body!=null)req.setEntity(new StringEntity(json.writeValueAsString(body),ContentType.APPLICATION_JSON));
                return client.execute(req,res->{
                    int status=res.getCode();
                    if(status<200||status>=300){
                        String msg=switch(status){case 401->"集群凭据无效或已过期";case 403->"集群 RBAC 不允许当前操作";case 404->"目标资源不存在";case 409->"目标资源版本发生变化";case 429->"集群暂时限流，请稍后重试";default->"API Server 返回 HTTP "+status;};
                        // Upstream 401 must not sign the user out of OpsMind.
                        throw new BizException(status==401?403:(List.of(403,404,409,429).contains(status)?status:502),msg);
                    }
                    if(res.getEntity()==null)return "";
                    var bytes=res.getEntity().getContent().readNBytes(limit+1);
                    if(bytes.length>limit)throw new BizException(413,"集群返回数据过大，请缩小读取范围");
                    return new String(bytes,StandardCharsets.UTF_8);
                });
            }
        }catch(BizException e){throw e;}catch(GeneralSecurityException|javax.net.ssl.SSLException e){
            throw new BizException(502,"集群 TLS 校验失败，请核对 API 地址与 CA 证书");
        }catch(IOException e){throw new BizException(502,"无法连接集群或响应超时，请核对网络与地址");}
    }
}

