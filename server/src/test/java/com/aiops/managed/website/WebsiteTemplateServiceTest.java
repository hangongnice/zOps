package com.aiops.managed.website;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class WebsiteTemplateServiceTest {
    @Test
    void migrationAndCrudAreIsolatedByAccount() throws Exception {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        try (var in = getClass().getResourceAsStream("/db/migration/V123__website_template.sql")) {
            assertNotNull(in);
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            jdbc.execute(sql); jdbc.execute(sql);
        }
        var service = new WebsiteTemplateService(jdbc);
        var form = new WebsiteTemplateService.Form("测试模板", "备注", "<h1>{{title}}</h1>");
        service.save(1, null, form);
        long id = service.list(1).getFirst().id();
        assertNull(service.list(1).getFirst().html(), "列表不加载 HTML 大字段");
        assertTrue(service.list(2).isEmpty());
        assertEquals(404, assertThrows(BizException.class, () -> service.get(2, id)).getCode());
        assertThrows(BizException.class, () -> service.save(2, id, form));
        assertThrows(BizException.class, () -> service.delete(2, id));
        service.save(1, id, new WebsiteTemplateService.Form("已修改", "", "<p>新版</p>"));
        assertEquals("<p>新版</p>", service.get(1, id).html());
        service.delete(1, id);
        assertTrue(service.list(1).isEmpty());
        jdbc.execute("SHUTDOWN");
    }
    @Test
    void rejectsEmptyAndOversizedInputInUtf8Bytes() {
        assertThrows(BizException.class, () -> WebsiteTemplateService.validate(null));
        assertThrows(BizException.class, () -> WebsiteTemplateService.validate(new WebsiteTemplateService.Form(" ", "", "html")));
        assertThrows(BizException.class, () -> WebsiteTemplateService.validate(new WebsiteTemplateService.Form("a", "", "中".repeat(90000))));
        assertEquals("name", WebsiteTemplateService.validate(new WebsiteTemplateService.Form(" name ", null, "html")).name());
    }
}
