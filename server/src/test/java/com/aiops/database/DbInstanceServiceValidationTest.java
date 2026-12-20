package com.aiops.database;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.DbRepositories;
import com.aiops.security.SecurityService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 数据库实例字段约束与批量读取（R21 / R23）。 */
class DbInstanceServiceValidationTest {

    private final DbRepositories.DbInstanceRepo repo = mock(DbRepositories.DbInstanceRepo.class);
    private final HostService hostService = mock(HostService.class);
    private final SecurityService crypto = mock(SecurityService.class);
    private final DbInstanceService service = new DbInstanceService(repo, hostService, crypto);

    private final Host host1 = host(1L, "db-1");
    private final Host host2 = host(2L, "db-2");

    @BeforeEach
    void setUp() {
        when(hostService.require(1L)).thenReturn(host1);
        when(hostService.require(2L)).thenReturn(host2);
        when(crypto.encrypt(anyString())).thenReturn("encrypted");
        when(repo.save(any(DbInstance.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createRejectsFieldsThatWouldOtherwiseBecomeConflict() {
        assert400(() -> service.create(request("x".repeat(65), 1L, "mysql", 3306, "reader",
            "password", null), "alice"));
        assert400(() -> service.create(request("orders", 1L, "mysql", 3306, "u".repeat(65),
            "password", null), "alice"));
        assert400(() -> service.create(request("orders", 1L, "mysql", 3306, "reader",
            "password", "n".repeat(256)), "alice"));
        assert400(() -> service.create(request("orders", 1L, "mysql", 0, "reader",
            "password", null), "alice"));
        assert400(() -> service.create(request("orders", 1L, "mysql", 65536, "reader",
            "password", null), "alice"));
        // 新增必须填口令；编辑才允许留空。
        assert400(() -> service.create(request("orders", 1L, "mysql", 3306, "reader",
            "  ", null), "alice"));
        verify(repo, never()).save(any(DbInstance.class));
    }

    @Test
    void redisRegistrationAllowsDefaultUserAndNoPassword() {
        DbInstanceService.View view = service.create(request("cache", 1L, "redis", 16379,
            "", null, null), "alice");
        assertEquals("redis", view.engine());
        assertEquals("", view.dbUser());
        verify(crypto).encrypt("");
    }

    @Test
    void updateWithBlankPasswordKeepsStoredCredential() {
        DbInstance stored = new DbInstance();
        stored.setId(7L);
        stored.setName("orders");
        stored.setHostId(1L);
        stored.setEngine(DbInstance.ENGINE_MYSQL);
        stored.setPort(3306);
        stored.setDbUser("reader");
        stored.setPasswordEnc("old-encrypted");
        stored.setCreatedBy("alice");
        when(repo.findById(7L)).thenReturn(Optional.of(stored));

        service.update(7L, request("orders-2", null, "mysql", 3306, "reader", "   ", null),
            "alice");

        assertEquals("old-encrypted", stored.getPasswordEnc(), "编辑留空不能覆盖旧口令");
        verify(crypto, never()).encrypt(anyString());
    }

    @Test
    void listReadsHostsInOneBatch() {
        DbInstance a = instance(1L, 1L);
        DbInstance b = instance(2L, 1L);
        DbInstance c = instance(3L, 2L);
        when(repo.findByCreatedByOrderByIdDesc("alice")).thenReturn(List.of(a, b, c));
        when(hostService.namesByIds(any())).thenReturn(java.util.Map.of(1L, host1.getName(), 2L, host2.getName()));

        List<DbInstanceService.View> views = service.list("alice");

        assertEquals(3, views.size());
        assertEquals("db-1", views.get(0).hostName());
        assertEquals("db-2", views.get(2).hostName());
        verify(hostService).namesByIds(List.of(1L, 2L));
        verify(hostService, never()).require(anyLong());
    }

    @Test
    void beanValidationMirrorsColumnLimits() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

        Set<ConstraintViolation<DbInstanceService.Request>> tooLong = validator.validate(
            request("x".repeat(65), 1L, "mysql", 3306, "reader", "password", null));
        assertFalse(tooLong.isEmpty(), "超长名称必须在进入 Service 前被 Bean Validation 拒绝");

        Set<ConstraintViolation<DbInstanceService.Request>> badPort = validator.validate(
            request("orders", 1L, "mysql", 65536, "reader", "password", null));
        assertFalse(badPort.isEmpty());

        Set<ConstraintViolation<DbInstanceService.Request>> badEngine = validator.validate(
            request("orders", 1L, "oracle", 1521, "reader", "password", null));
        assertFalse(badEngine.isEmpty());
    }

    private static DbInstanceService.Request request(String name, Long hostId, String engine,
                                                     Integer port, String user, String password,
                                                     String note) {
        return new DbInstanceService.Request(name, hostId, engine, port, user, password, note);
    }

    private static DbInstance instance(Long id, Long hostId) {
        DbInstance d = new DbInstance();
        d.setId(id);
        d.setName("db-" + id);
        d.setHostId(hostId);
        d.setEngine(DbInstance.ENGINE_MYSQL);
        d.setPort(3306);
        d.setDbUser("reader");
        d.setPasswordEnc("enc");
        d.setCreatedBy("alice");
        return d;
    }

    private static Host host(Long id, String name) {
        Host h = new Host();
        h.setId(id);
        h.setName(name);
        h.setHost("10.0.0." + id);
        h.setPort(22);
        return h;
    }

    private static void assert400(Runnable action) {
        BizException e = assertThrows(BizException.class, action::run);
        assertEquals(400, e.getCode(), e.getMessage());
    }
}
