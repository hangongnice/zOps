package com.aiops.release;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebsiteClusterRemoteTest {
    @Test void activationRequiresVersionAndEveryMemberAndSendsConditionalRevision() throws Exception {
        var managed=mock(ManagedExecutor.class);var json=new ObjectMapper();var helper=new WebsiteClusterRemote(managed,json);
        String cluster=ReleaseService.id(),request=ReleaseService.id(),project=ReleaseService.id(),pkgId=ReleaseService.id();
        var s=new WebsiteClusterService.Entry(cluster,project,1,"组",3,"入口","192.0.2.3","x",8088,18089,"example.test","3/8088",request,null);
        var r=new WebsiteClusterService.Request(request,cluster,pkgId,"DEPLOY","ACTIVATING",3,"alice",null,null,null,"x","",0);
        var pkg=new ReleaseService.Artifact(pkgId,project,"v1","site.zip","7".repeat(64),500,"alice",0,true);
        var nodes=List.of(new WebsiteClusterService.Member(request,ReleaseService.id(),1,"A","192.0.2.1",8080,"/",ReleaseService.id(),"VERIFIED",""),
            new WebsiteClusterService.Member(request,ReleaseService.id(),2,"B","192.0.2.2",8080,"/ping",ReleaseService.id(),"VERIFIED",""));
        String prefix="{\"ok\":true,\"present\":true,\"requestId\":\""+request+"\",\"digest\":\""+pkg.digest()+"\",\"verifiedNodes\":";
        when(managed.writeRelease(eq(3L),eq("alice"),anyString(),anyString(),anyInt())).thenReturn(prefix+"1}",prefix+"2}");
        assertThrows(BizException.class,()->helper.activate(s,r,nodes,pkg));
        helper.activate(s,r,nodes,pkg);var command=ArgumentCaptor.forClass(String.class);
        verify(managed,times(2)).writeRelease(eq(3L),eq("alice"),anyString(),command.capture(),eq(120));
        String cmd=command.getValue();String payload=cmd.substring(cmd.lastIndexOf(" '")+2,cmd.length()-1);
        var packet=json.readTree(new String(Base64.getDecoder().decode(payload),StandardCharsets.UTF_8));
        assertTrue(packet.has("expectedRequestId"));assertTrue(packet.get("expectedRequestId").isNull());
        assertEquals("gateway",packet.get("role").asText());assertEquals(2,packet.get("members").size());
        assertEquals("/ping",packet.get("members").get(1).get("healthPath").asText());
    }
}
