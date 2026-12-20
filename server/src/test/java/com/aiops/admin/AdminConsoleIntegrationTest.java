package com.aiops.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 运营分析和模型管理的真实 SQL 集成测试。
 *
 * <p>单元测试用 mock 验证不了 JPQL：group by、coalesce、distinct 写错时
 * 只有真连数据库才会暴露。两个接口都只读，不清理数据。
 */
@SpringBootTest
@ActiveProfiles("test")
class AdminConsoleIntegrationTest {

    @Autowired AdminService service;

    @Test
    void analytics_queriesExecuteAgainstRealDatabase() {
        Map<String, Object> r = service.analytics(7);

        assertEquals(7, r.get("days"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> trend = (List<Map<String, Object>>) r.get("usageTrend");
        assertEquals(7, trend.size(), "固定输出 7 天，没有数据的天补零");
        assertNotNull(r.get("userUsageTop"));
        assertNotNull(r.get("funnel"));
        assertNotNull(r.get("modelDistribution"));
        assertNotNull(r.get("sessionDepth"));
    }

    @Test
    void models_queriesExecuteAgainstRealDatabase() {
        Map<String, Object> r = service.models();

        assertNotNull(r.get("free"));
        assertNotNull(r.get("today"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> users = (List<Map<String, Object>>) r.get("users");
        assertTrue(users.isEmpty() || users.get(0).containsKey("hasOwnKey"),
            "用户配置必须给出是否配置了自己的 Key");
    }
}
