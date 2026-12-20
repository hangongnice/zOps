package com.aiops.script;

import com.aiops.common.BizException;
import com.aiops.common.LibraryAccess;
import com.aiops.config.SystemConfigService;
import com.aiops.container.ComposeTemplateService;
import com.aiops.repo.UserRepositories;
import com.aiops.team.*;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:library_visibility;MODE=MySQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class LibraryVisibilityIntegrationTest {
    @Autowired SystemConfigService config;
    @Autowired LibraryAccess access;
    @Autowired UserRepositories.UserRepo users;
    @Autowired TeamService teams;
    @Autowired ScriptLibraryService scripts;
    @Autowired ComposeTemplateService compose;
    private SysUser user() {
        SysUser u = new SysUser(); u.setUsername("lib"+UUID.randomUUID().toString().substring(0,8));
        u.setPassword("x"); u.setRole(SysUser.ROLE_USER); u.setStatus(1); return users.save(u);
    }

    @Test void privateTeamBuiltinAndRevocationShareOneAccessRule() {
        var owner=user(); var reader=user(); var outsider=user();
        String a=owner.getUsername(), b=reader.getUsername(), c=outsider.getUsername();
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"enterprise");
        var team=teams.createTeam("lib"+UUID.randomUUID(), "", owner);
        teams.acceptInvitation(teams.inviteMember(team.getId(),reader.getId(),TeamRole.READONLY,owner.getId()).getId(),reader.getId());
        var script=scripts.create("same",null,"uptime",null,a,null);
        var tpl=compose.create("same",null,"services: {}",a,null);
        scripts.create("same",null,"other",null,c,null);
        compose.create("same",null,"other",c,null);
        assertThrows(BizException.class,()->scripts.clone(script.getId(),b));
        assertThrows(BizException.class,()->compose.require(tpl.getId(),access.viewer(b)));
        assertTrue(scripts.list(b).stream().anyMatch(ScriptLibrary::isSystem));
        scripts.update(script.getId(),"same",null,"uptime",null,a,team.getId(),true);
        compose.update(tpl.getId(),"same",null,"services: {}",a,team.getId(),true);
        assertEquals(script.getId(),scripts.require(script.getId(),b).getId());
        assertEquals(tpl.getId(),compose.require(tpl.getId(),access.viewer(b)).getId());
        assertThrows(BizException.class,()->scripts.delete(script.getId(),b));
        assertThrows(BizException.class,()->compose.delete(tpl.getId(),b));
        assertThrows(BizException.class,()->scripts.require(script.getId(),c));
        var copy=scripts.clone(script.getId(),b);
        assertNull(copy.getTeamId()); assertEquals(reader.getId(),copy.getOwnerId());
        var imp=new ScriptLibrary(); imp.setName("import"); imp.setScript("uptime"); imp.setTeamId(team.getId());
        assertEquals(1,scripts.importAll(List.of(imp),b).imported());
        assertFalse(scripts.list(a).stream().anyMatch(s -> s.getName().equals("import")));
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"personal");
        assertThrows(BizException.class,()->scripts.require(script.getId(),a));
        assertThrows(BizException.class,()->compose.require(tpl.getId(),access.viewer(b)));
        assertThrows(BizException.class,()->compose.create("bad",null,"test",a,team.getId()));
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"enterprise");
        teams.leaveTeam(team.getId(),reader.getId());
        assertFalse(scripts.list(b).stream().anyMatch(s->s.getId().equals(script.getId())));
        assertThrows(BizException.class,()->scripts.require(script.getId(),b));
        assertThrows(BizException.class,()->compose.require(tpl.getId(),access.viewer(b)));
        assertEquals(copy.getId(),scripts.require(copy.getId(),b).getId());
    }
}
