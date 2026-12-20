package com.aiops.group;

import lombok.Getter;
import lombok.Setter;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 业务对象的增删改查。
 *
 * <p>归属规则与主机一致：所有人（含管理员）只能看和管自己创建的对象。
 * 对象里的主机也必须是本人可用的，避免借别人的主机名做探测。
 */
@Service
public class HostGroupService {

    private final HostRepositories.HostGroupRepo repo;
    private final HostService hosts;

    public HostGroupService(HostRepositories.HostGroupRepo repo, HostService hosts) {
        this.repo = repo;
        this.hosts = hosts;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(String operator) {
        List<HostGroup> groups = repo.findByCreatedByOrderByIdDesc(operator);
        Map<Long, Host> hostById = loadHosts(groups, operator);
        List<Map<String, Object>> out = new ArrayList<>();
        for (HostGroup g : groups) {
            out.add(toView(g, hostById));
        }
        return out;
    }

    /** 一次把所有对象涉及的主机取回来，避免「对象数 × 每台主机」次查询。 */
    private Map<Long, Host> loadHosts(List<HostGroup> groups, String operator) {
        Set<Long> ids = new LinkedHashSet<>();
        for (HostGroup g : groups) {
            ids.addAll(g.getHostIds());
        }
        return hosts.listVisibleSubset(operator, ids).stream()
            .collect(java.util.stream.Collectors.toMap(Host::getId, h -> h));
    }

    @Transactional
    public Map<String, Object> create(Request req, String operator) {
        String name = normalizeName(req.getName());
        if (repo.findByCreatedByAndName(operator, name).isPresent()) {
            throw new BizException(400, "已经有同名对象：" + name);
        }
        HostGroup g = new HostGroup();
        g.setName(name);
        g.setDescription(trim(req.getDescription()));
        g.setType(normalizeType(req.getType()));
        g.setCreatedBy(operator);
        g.setHostIds(validateHosts(req.getHostIds(), operator));
        return toView(repo.save(g));
    }

    @Transactional
    public Map<String, Object> update(Long id, Request req, String operator) {
        HostGroup g = requireOwned(id, operator);
        String name = normalizeName(req.getName());
        repo.findByCreatedByAndName(operator, name)
            .filter(other -> !other.getId().equals(id))
            .ifPresent(other -> {
                throw new BizException(400, "已经有同名对象：" + name);
            });
        g.setName(name);
        g.setDescription(trim(req.getDescription()));
        g.setType(normalizeType(req.getType()));
        g.setHostIds(validateHosts(req.getHostIds(), operator));
        return toView(repo.save(g));
    }

    @Transactional
    public void delete(Long id, String operator) {
        repo.delete(requireOwned(id, operator));
    }

    /** 诊断时使用：返回对象内主机 id，同时校验对象归属。 */
    @Transactional(readOnly = true)
    public Set<Long> hostIdsOf(Long id, String operator) {
        HostGroup group = requireOwned(id, operator);
        Map<Long, Host> visible = loadHosts(List.of(group), operator);
        Set<Long> ids = new LinkedHashSet<>();
        for (Long hostId : group.getHostIds()) {
            Host h = visible.get(hostId);
            if (h != null) {
                hosts.assertCanUse(h, operator);
                ids.add(hostId);
            }
        }
        return ids;
    }

    @Transactional(readOnly = true)
    public HostGroup requireOwned(Long id, String operator) {
        HostGroup g = repo.findById(id).orElse(null);
        if (g == null) {
            throw new BizException(404, "对象不存在：" + id);
        }
        if (!"system".equals(operator) && !operator.equals(g.getCreatedBy())) {
            throw new BizException(403, "只有创建这个对象的人可以使用或修改它");
        }
        return g;
    }

    private Set<Long> validateHosts(List<Long> ids, String operator) {
        Set<Long> out = new LinkedHashSet<>();
        if (ids != null) {
            for (Long id : ids) {
                if (id == null) {
                    continue;
                }
                Host h = hosts.require(id);
                hosts.assertCanUse(h, operator);
                out.add(id);
            }
        }
        if (out.isEmpty()) {
            throw new BizException(400, "对象里至少要有一台主机");
        }
        return out;
    }

    private Map<String, Object> toView(HostGroup g) {
        return toView(g, loadHosts(List.of(g), g.getCreatedBy()));
    }

    private Map<String, Object> toView(HostGroup g, Map<Long, Host> hostById) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", g.getId());
        m.put("name", g.getName());
        m.put("description", g.getDescription());
        m.put("type", g.getType());
        m.put("createdAt", g.getCreatedAt());
        m.put("updatedAt", g.getUpdatedAt());

        List<Map<String, Object>> hosts = new ArrayList<>();
        for (Long hid : g.getHostIds()) {
            Host h = hostById.get(hid);
            if (h == null) {
                // 主机已被删除：对象里保留 id，但视图和编辑都不再展示它
                continue;
            }
            Map<String, Object> hm = new LinkedHashMap<>();
            hm.put("id", h.getId());
            hm.put("name", h.getName());
            hm.put("host", h.getHost());
            hm.put("port", h.getPort());
            hosts.add(hm);
        }
        m.put("hosts", hosts);
        m.put("hostIds", hosts.stream().map(h -> h.get("id")).toList());
        return m;
    }

    private static String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            throw new BizException(400, "对象名称不能为空");
        }
        String n = name.trim();
        if (n.length() > 64) {
            throw new BizException(400, "对象名称最长 64 个字符");
        }
        return n;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return HostGroup.TYPE_GROUP;
        }
        String t = type.trim().toUpperCase();
        if (!HostGroup.TYPE_GROUP.equals(t) && !HostGroup.TYPE_CLUSTER.equals(t)) {
            throw new BizException(400, "对象类型只能是业务对象或集群");
        }
        return t;
    }

    public static class Request {
        @Getter @Setter
        private String name;
        @Getter @Setter
        private String description;
        @Getter @Setter
        private String type;
        @Getter @Setter
        private List<Long> hostIds;
    }
}
