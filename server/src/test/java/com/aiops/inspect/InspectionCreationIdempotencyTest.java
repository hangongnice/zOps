package com.aiops.inspect;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.security.AuthInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@ActiveProfiles("test")
class InspectionCreationIdempotencyTest {
    @Autowired InspectionController controller;
    @Autowired InspectRepositories.InspectionPolicyRepo policies;
    @Autowired HostRepositories.HostRepo hosts;

    private String owner;
    private Host host;

    @BeforeEach
    void setUp() {
        owner = "idem_" + UUID.randomUUID().toString().substring(0, 8);
        host = new Host();
        host.setName("测试主机"); host.setHost("example.test"); host.setUsername("tester");
        host.setPasswordEnc("test-only"); host.setCreatedBy(owner);
        host = hosts.saveAndFlush(host);
    }

    @AfterEach
    void cleanUp() {
        policies.deleteAll(policies.findByCreatedByOrderByIdAsc(owner));
        hosts.deleteById(host.getId());
    }

    private InspectionPolicy body(String focus) {
        InspectionPolicy p = new InspectionPolicy();
        p.setName("每日巡检"); p.setHostIds(host.getId().toString()); p.setFocus(focus);
        p.setCronExpr("0 9 * * *"); p.setEnabled(0); p.setMailNotify(0);
        return p;
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USERNAME, owner);
        return request;
    }

    @Test
    void unverifiedHostCannotEnableInspection() {
        InspectionPolicy req = body("检查磁盘");
        var draft = controller.create(req, null, request()).getData();
        req.setEnabled(1);
        assertEquals(409, assertThrows(BizException.class, () -> controller.create(req, null, request())).getCode());
        assertEquals(409, assertThrows(BizException.class, () -> controller.update(draft.getId(), req, request())).getCode());
    }

    @Test
    void retryReturnsOriginalAndChangedPayloadConflicts() {
        String key = UUID.randomUUID().toString();
        var first = controller.create(body("检查磁盘"), key, request()).getData();
        var retried = controller.create(body("检查磁盘"), key, request()).getData();
        assertEquals(first.getId(), retried.getId());
        assertEquals(1, policies.findByCreatedByOrderByIdAsc(owner).size());
        BizException error = assertThrows(BizException.class,
            () -> controller.create(body("检查内存"), key, request()));
        assertEquals(409, error.getCode());
    }

    @Test
    void malformedRequestKeyIsRejectedBeforeCreatingAnything() {
        BizException error = assertThrows(BizException.class,
            () -> controller.create(body("检查磁盘"), "not-a-uuid", request()));
        assertEquals(400, error.getCode());
        assertEquals(0, policies.findByCreatedByOrderByIdAsc(owner).size());
    }

    @Test
    void simultaneousIdenticalRequestsCreateOnlyOnePolicy() throws Exception {
        String key = UUID.randomUUID().toString();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); return controller.create(body("检查磁盘"), key, request()).getData().getId(); });
            var b = pool.submit(() -> { start.await(); return controller.create(body("检查磁盘"), key, request()).getData().getId(); });
            start.countDown();
            assertEquals(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
        assertEquals(1, policies.findByCreatedByOrderByIdAsc(owner).size());
    }
}
