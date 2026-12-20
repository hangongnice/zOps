package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 智能体名片的加载与查询。
 *
 * <p>启动时从 {@code classpath:agents/*.yaml} 读取并校验：
 * key 唯一、提示词非空、工具池只含只读的 {@code check}。
 * 任何一条不满足都直接启动失败 —— 智能体团队的安全前提是"智能体没有手"。
 */
@Component
public class AgentRoleRegistry {

    private static final Logger log = LoggerFactory.getLogger(AgentRoleRegistry.class);

    /** 固定清单而非目录扫描：jar 内遍历目录不可靠，新增名片时同步加一行即可。 */
    private static final List<String> FILES = List.of(
        // 排查
        "network.yaml",
        "system.yaml",
        "database.yaml",
        "security.yaml",
        "app.yaml",
        "container.yaml",
        "k8s-workload.yaml",
        "k8s-service.yaml",
        "k8s-node.yaml",
        "storage.yaml",
        "middleware.yaml",
        "performance.yaml",
        "frontend.yaml",
        "backend.yaml",
        "fullstack.yaml",
        "website.yaml",
        "miniprogram.yaml",
        "devops.yaml",
        "code-review.yaml",
        "ai-agent.yaml",
        "mobile.yaml",
        "qa.yaml",
        "product.yaml",
        "api.yaml",
        "routing.yaml",
        "firewall.yaml",
        "dns-lb.yaml",
        "vpn.yaml",
        "logs.yaml",
        "backup.yaml",
        "certificate.yaml",
        // 部署
        "architect.yaml",
        "deploy-security.yaml",
        "deploy-ops.yaml",
        "deploy-database.yaml",
        "deploy-container.yaml",
        "deploy-network.yaml",
        "deploy-middleware.yaml",
        "deploy-monitor.yaml",
        "deploy-backup.yaml",
        "deploy-domain.yaml",
        "deploy-fullstack.yaml",
        "deploy-frontend.yaml",
        "deploy-backend.yaml"
    );

    private final Map<String, AgentRole> byKey;

    public AgentRoleRegistry() {
        this(FILES);
    }

    AgentRoleRegistry(List<String> files) {
        Map<String, AgentRole> map = new LinkedHashMap<>();
        for (String file : files) {
            AgentRole role = load("/agents/" + file);
            if (role.autoMatch().isEmpty() || role.autoMatch().stream().anyMatch(String::isBlank)
                    || role.evidenceTags().isEmpty() || role.evidenceTags().stream().anyMatch(String::isBlank)) {
                throw new IllegalStateException("专家缺少自动匹配词或证据标签：" + role.key());
            }
            if (!role.readOnlyOnly()) {
                throw new IllegalStateException(
                    "智能体 " + role.key() + " 含执行类工具，智能体团队只允许只读：" + role.tools());
            }
            if (map.putIfAbsent(role.key(), role) != null) {
                throw new IllegalStateException("智能体 key 重复：" + role.key());
            }
        }
        this.byKey = Collections.unmodifiableMap(map);
        log.info("已加载 {} 张智能体名片", byKey.size());
    }

    public List<AgentRole> forTask(TaskMode mode) {
        return byKey.values().stream()
            .filter(r -> r.appliesTo() == mode)
            .toList();
    }

    public Optional<AgentRole> byKey(String key) {
        return Optional.ofNullable(byKey.get(key));
    }

    public Set<String> keys() {
        return byKey.keySet();
    }

    public int size() {
        return byKey.size();
    }

    @SuppressWarnings("unchecked")
    private AgentRole load(String path) {
        try (InputStream in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到智能体名片：" + path);
            }
            Map<String, Object> m = new Yaml().load(in);
            String key = str(m, "key");
            String name = str(m, "name");
            String prompt = str(m, "prompt");
            if (key.isBlank() || name.isBlank() || prompt.isBlank()) {
                throw new IllegalStateException("名片字段不完整：" + path);
            }
            return new AgentRole(
                key,
                name,
                str(m, "description"),
                TaskMode.fromWire(str(m, "appliesTo")),
                str(m, "model"),
                num(m, "maxTurns"),
                list(m, "tools"),
                list(m, "disallowedTools"),
                str(m, "color"),
                prompt,
                list(m, "autoMatch"),
                list(m, "evidenceTags"),
                Boolean.TRUE.equals(m.get("canLead")));
        } catch (IOException e) {
            throw new IllegalStateException("读取智能体名片失败：" + path, e);
        }
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static int num(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static List<String> list(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            for (Object o : l) {
                out.add(String.valueOf(o));
            }
            return out;
        }
        return List.of();
    }
}
