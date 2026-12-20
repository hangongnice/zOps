package com.aiops.managed.website;

import com.aiops.common.BizException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Service
public class WebsiteTemplateService {
    private final JdbcTemplate jdbc;
    public WebsiteTemplateService(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public record Form(String name, String remark, String html) {}
    public record Template(long id, String name, String remark, String html, String updatedAt) {}

    public List<Template> list(long owner) {
        return jdbc.query("SELECT id,name,remark,updated_at FROM website_template WHERE owner_id=? ORDER BY id DESC",
            (rs, n) -> new Template(rs.getLong("id"), rs.getString("name"), rs.getString("remark"), null,
                rs.getTimestamp("updated_at").toInstant().toString()), owner);
    }
    public Template get(long owner, long id) {
        return jdbc.query("SELECT * FROM website_template WHERE owner_id=? AND id=?", (rs, n) ->
            new Template(rs.getLong("id"), rs.getString("name"), rs.getString("remark"), rs.getString("html"),
                rs.getTimestamp("updated_at").toInstant().toString()), owner, id)
            .stream().findFirst().orElseThrow(() -> new BizException(404, "模板不存在"));
    }
    public void save(long owner, Long id, Form input) {
        Form f = validate(input);
        if (id == null) {
            jdbc.update("INSERT INTO website_template(owner_id,name,remark,html,updated_at) VALUES(?,?,?,?,CURRENT_TIMESTAMP(6))",
                owner, f.name(), f.remark(), f.html());
        } else {
            get(owner, id);
            jdbc.update("UPDATE website_template SET name=?,remark=?,html=?,updated_at=CURRENT_TIMESTAMP(6) WHERE owner_id=? AND id=?",
                f.name(), f.remark(), f.html(), owner, id);
        }
    }
    public void delete(long owner, long id) {
        if (jdbc.update("DELETE FROM website_template WHERE owner_id=? AND id=?", owner, id) == 0)
            throw new BizException(404, "模板不存在");
    }
    static Form validate(Form f) {
        if (f == null || f.name() == null || f.name().isBlank() || f.name().trim().length() > 120)
            throw new BizException(400, "模板名称不能为空且最长 120 字符");
        if (f.html() == null || f.html().isBlank() || f.html().getBytes(StandardCharsets.UTF_8).length > 262144)
            throw new BizException(400, "请填写 HTML，大小不能超过 256 KB");
        String remark = f.remark() == null ? "" : f.remark().trim();
        if (remark.length() > 500) throw new BizException(400, "备注最长 500 字符");
        return new Form(f.name().trim(), remark, f.html());
    }
}
