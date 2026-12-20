package com.aiops.managed;
import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
class ManagedReadScriptTest {
    @Test void readUsesHostAccessAndStdinWithoutWriteEnablement(){
        var hosts=mock(HostService.class);var ssh=mock(SshExecutor.class);var audit=mock(AuditQueryService.class);
        var executor=new ManagedExecutor(hosts,ssh,new SshReadGate(1),audit,mock(UserRepositories.UserRepo.class));
        var host=new Host();host.setId(1L);host.setHostKeyFp("trusted");
        when(hosts.require(1L)).thenReturn(host);when(hosts.decryptPassword(host)).thenReturn("ssh-secret");
        byte[] bytes="fixed-read-template".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(ssh.execWithInput(host,"ssh-secret","bash -s",45,bytes)).thenReturn(new SshExecutor.SshExecResult(0,"{}","",1,false,null));
        assertEquals("{}",executor.runReadScript(1,"alice","trusted",null,"Jenkins 查询 jobs",ManagedSource.JENKINS,bytes,45));
        verify(hosts).assertCanUse(host,"alice");verify(hosts,never()).assertCanManageHost(any(),anyString());
        verify(ssh).execWithInput(host,"ssh-secret","bash -s",45,bytes);
        assertThrows(BizException.class,()->executor.runAdminScript(1,"alice","trusted",null,"trigger",ManagedSource.JENKINS,bytes,45));
        assertThrows(BizException.class,()->executor.runReadScript(1,"alice","changed",null,"read",ManagedSource.JENKINS,bytes,45));
    }
}
