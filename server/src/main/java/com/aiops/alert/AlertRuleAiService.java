package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmClient;
import com.aiops.llm.LlmUserContext;
import com.aiops.llm.OpenAiCompatibleClient;
import com.aiops.metric.HostMetric;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 告警规则 AI 辅助生成与阈值建议服务。
 *
 * <p>结合当前用户可见主机的近期真实采样基线（均值/峰值/最新值）与已有规则清单，
 * 调用用户当前配置的模型把自然语言监控诉求转为可直接落库的结构化告警规则草稿。
 */
@Service
public class AlertRuleAiService {

    private static final int MAX_CONTEXT_HOSTS = 12;
    private static final int SAMPLE_WINDOW = 60;
    private static final Set<String> METRICS = Set.of(
        AlertRule.METRIC_CPU, AlertRule.METRIC_MEM, AlertRule.METRIC_DISK, AlertRule.METRIC_LOAD);
    private static final Set<String> COMPARATORS = Set.of(
        AlertRule.OP_GT, AlertRule.OP_GE, AlertRule.OP_LT, AlertRule.OP_LE);
    private static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2", "P3");

    private static final String SYSTEM_PROMPT = """
        你是服务器运维监控平台的告警规则架构师。
        你的任务是根据用户的自然语言描述、主机近期真实监控基线以及已有规则，生成一条合理、可直接保存的告警规则草稿。

        只输出一个合法 JSON 对象，不要包含 Markdown 代码块、解释文字或多余字段：
        {
          "name": "简明规则名称（最多 32 字，中文）",
          "metric": "cpu | mem | disk | load1 之一",
          "comparator": "gt | ge | lt | le 之一",
          "threshold": 数值（百分比指标 1~99；load1 按主机核数合理取值）,
          "durationCount": 整数（1~60，常规 2~5 次连续采样防抖）,
          "priority": "P0 | P1 | P2 | P3 之一（P0 紧急，P1 严重，P2 警告，P3 提示）",
          "scope": "all | hosts 之一",
          "targetHostIds": [数字主机ID，仅 scope=hosts 时填写，必须来自上方主机清单],
          "reason": "1~2 句精炼中文说明：引用主机真实基线解释为何建议该阈值、连续次数与级别"
        }

        规则约束：
        1. metric 严格限定为 cpu / mem / disk / load1 四选一，禁止发明其他指标名。
        2. 除非用户明确点名某台或某几台主机，否则 scope 设为 "all" 且 targetHostIds 为 []。
        3. 若用户未写具体诉求，请结合主机基线和已有规则，推荐一条最有价值、尚未被已有规则覆盖的告警规则。
        4. 阈值需高于当前正常均值留出合理余量，避免规则一开启就持续误报；若主机磁盘或负载已接近风险线，应在 reason 里点明。
        """;

    private final LlmClient llm;
    private final HostService hosts;
    private final MetricRepositories.HostMetricRepo metricRepo;
    private final AlertRepositories.AlertRuleRepo ruleRepo;
    private final ObjectMapper mapper;

    public AlertRuleAiService(LlmClient llm,
                              HostService hosts,
                              MetricRepositories.HostMetricRepo metricRepo,
                              AlertRepositories.AlertRuleRepo ruleRepo,
                              ObjectMapper mapper) {
        this.llm = llm;
        this.hosts = hosts;
        this.metricRepo = metricRepo;
        this.ruleRepo = ruleRepo;
        this.mapper = mapper;
    }

    public DraftResponse draft(SysUser user, boolean personalMode, DraftRequest req) {
        String prompt = req == null || req.getPrompt() == null ? "" : req.getPrompt().trim();
        if (prompt.length() > 600) {
            throw new BizException(400, "描述过长（最多 600 字）");
        }

        List<Host> accessible = accessibleHosts(user, personalMode);
        Map<Long, Host> hostById = new LinkedHashMap<>();
        for (Host h : accessible) {
            if (h.getId() != null) hostById.put(h.getId(), h);
        }

        List<Host> contextHosts = selectContextHosts(accessible, hostById, req == null ? null : req.getHostIds());
        List<HostBaseline> baselines = collectBaselines(contextHosts);
        List<AlertRule> existingRules = visibleRules(user, personalMode);

        String userPrompt = buildUserPrompt(prompt, req == null ? null : req.getMetric(), baselines, existingRules);

        String raw;
        LlmUserContext.set(user.getId(), !personalMode && user.isAdmin());
        try {
            raw = llm.chat(List.of(
                LlmClient.ChatMessage.system(SYSTEM_PROMPT),
                LlmClient.ChatMessage.user(userPrompt)));
        } catch (LlmClient.LlmException e) {
            throw new BizException(400, e.friendlyMessage());
        } finally {
            LlmUserContext.clear();
        }

        return parseAndValidate(raw, hostById, baselines);
    }

    private List<Host> accessibleHosts(SysUser user, boolean personalMode) {
        if (personalMode) {
            return hosts.listVisible(user.getUsername()).stream()
                .filter(h -> user.getUsername().equals(h.getCreatedBy()))
                .toList();
        }
        return hosts.listEntities();
    }

    private List<Host> selectContextHosts(List<Host> accessible, Map<Long, Host> hostById, List<Long> requestedIds) {
        if (requestedIds != null && !requestedIds.isEmpty()) {
            List<Host> picked = new ArrayList<>();
            for (Long id : requestedIds) {
                Host h = hostById.get(id);
                if (h != null && picked.size() < MAX_CONTEXT_HOSTS) picked.add(h);
            }
            if (!picked.isEmpty()) return picked;
        }
        return accessible.size() <= MAX_CONTEXT_HOSTS ? accessible : accessible.subList(0, MAX_CONTEXT_HOSTS);
    }

    private List<HostBaseline> collectBaselines(List<Host> targetHosts) {
        if (targetHosts.isEmpty()) return List.of();
        List<Long> ids = targetHosts.stream().map(Host::getId).toList();
        Map<Long, HostMetric> latestByHost = new LinkedHashMap<>();
        for (HostMetric m : metricRepo.latestByHostIds(ids)) {
            if (m != null && m.getHostId() != null) {
                latestByHost.putIfAbsent(m.getHostId(), m);
            }
        }
        List<HostBaseline> out = new ArrayList<>();
        for (Host h : targetHosts) {
            List<HostMetric> recent = metricRepo.recent(h.getId(), SAMPLE_WINDOW);
            HostMetric latest = !recent.isEmpty() ? recent.get(0) : latestByHost.get(h.getId());
            out.add(new HostBaseline(
                h.getId(),
                h.getName(),
                h.getSpecCpu(),
                latest == null ? null : round1(latest.getCpuPct()),
                peakOf(recent, HostMetric::getCpuPct),
                latest == null ? null : round1(latest.getMemPct()),
                peakOf(recent, HostMetric::getMemPct),
                latest == null ? null : round1(latest.getDiskPct()),
                latest == null ? null : round2(latest.getLoad1()),
                peakOf2(recent, HostMetric::getLoad1),
                recent.size()
            ));
        }
        return out;
    }

    private List<AlertRule> visibleRules(SysUser user, boolean personalMode) {
        return ruleRepo.findAllByOrderByIdAsc().stream()
            .filter(r -> !personalMode || (r.personalRule()
                ? user.getUsername().equals(r.getCreatedBy()) : "system".equals(r.getCreatedBy())))
            .toList();
    }

    private static String buildUserPrompt(String prompt, String preferredMetric,
                                          List<HostBaseline> baselines, List<AlertRule> existingRules) {
        StringBuilder sb = new StringBuilder();
        if (prompt.isEmpty()) {
            sb.append("用户诉求：请结合下方主机实时监控基线和已有告警规则，智能推荐一条最值得补充的告警规则。");
        } else {
            sb.append("用户诉求：").append(prompt);
        }
        if (preferredMetric != null && METRICS.contains(preferredMetric.trim().toLowerCase(Locale.ROOT))) {
            sb.append("\n当前表单选中指标提示：").append(preferredMetric.trim().toLowerCase(Locale.ROOT));
        }

        sb.append("\n\n当前可用主机及近期监控基线（最多 12 台，近 60 次采样）：\n");
        if (baselines.isEmpty()) {
            sb.append("- 暂无主机或暂无采样数据，请按通用服务器最佳实践给出建议。\n");
        } else {
            for (HostBaseline b : baselines) {
                sb.append("- hostId=").append(b.hostId())
                    .append("，名称=").append(b.hostName());
                if (b.cpuCores() != null && b.cpuCores() > 0) {
                    sb.append("，核心=").append(b.cpuCores()).append("C");
                }
                if (b.sampleCount() == 0 && b.cpuLatest() == null) {
                    sb.append("（暂无监控采样）\n");
                } else {
                    sb.append("：CPU当前=").append(fmtPct(b.cpuLatest())).append("/峰值=").append(fmtPct(b.cpuPeak()))
                        .append("，内存当前=").append(fmtPct(b.memLatest())).append("/峰值=").append(fmtPct(b.memPeak()))
                        .append("，磁盘=").append(fmtPct(b.diskLatest()))
                        .append("，1m负载当前=").append(fmtNum(b.load1Latest())).append("/峰值=").append(fmtNum(b.load1Peak()))
                        .append('\n');
                }
            }
        }

        sb.append("\n已有告警规则（避免生成完全重复的规则）：\n");
        if (existingRules.isEmpty()) {
            sb.append("- 无\n");
        } else {
            for (AlertRule r : existingRules) {
                sb.append("- ").append(r.getName())
                    .append(" [").append(r.getPriority()).append("]: ")
                    .append(r.getMetric()).append(' ').append(r.getComparator()).append(' ').append(r.getThreshold())
                    .append(" 连续 ").append(r.getDurationCount()).append(" 次，范围=").append(r.getScope())
                    .append(r.getTargetIds() == null ? "" : "(" + r.getTargetIds() + ")")
                    .append(Integer.valueOf(0).equals(r.getEnabled()) ? "（已停用）" : "")
                    .append('\n');
            }
        }
        return sb.toString();
    }

    private DraftResponse parseAndValidate(String raw, Map<Long, Host> hostById, List<HostBaseline> baselines) {
        String cleaned = extractJsonObject(OpenAiCompatibleClient.stripThink(raw));
        JsonNode node;
        try {
            node = mapper.readTree(cleaned);
        } catch (RuntimeException e) {
            throw new BizException(502, "模型返回内容不是有效 JSON，请重试或换一种描述方式");
        }
        if (node == null || !node.isObject()) {
            throw new BizException(502, "模型未返回有效的告警规则结构，请重试");
        }

        String metric = normalizeEnum(node.path("metric").asText(""), METRICS, AlertRule.METRIC_CPU);
        String comparator = normalizeEnum(node.path("comparator").asText(""), COMPARATORS, AlertRule.OP_GT);

        double rawThreshold = node.path("threshold").isNumber()
            ? node.path("threshold").asDouble()
            : parseDoubleOrDefault(node.path("threshold").asText(""), defaultThreshold(metric));
        double maxThreshold = AlertRule.METRIC_LOAD.equals(metric) ? 100000.0 : 100.0;
        double threshold = Math.max(0.0, Math.min(maxThreshold, rawThreshold));
        threshold = AlertRule.METRIC_LOAD.equals(metric) ? round2(threshold) : round1(threshold);

        int rawDuration = node.path("durationCount").isIntegralNumber()
            ? node.path("durationCount").asInt()
            : parseIntOrDefault(node.path("durationCount").asText(""), 3);
        int durationCount = Math.max(1, Math.min(60, rawDuration));

        String priority = normalizeUpperEnum(node.path("priority").asText(""), PRIORITIES, "P2");
        String level = ("P0".equals(priority) || "P1".equals(priority))
            ? AlertRule.LEVEL_CRITICAL : AlertRule.LEVEL_WARNING;

        Set<Long> validIds = new LinkedHashSet<>();
        JsonNode idsNode = node.path("targetHostIds");
        if (idsNode.isArray()) {
            for (JsonNode item : idsNode) {
                long id = item.isIntegralNumber() ? item.asLong() : parseLongOrZero(item.asText(""));
                if (id > 0 && hostById.containsKey(id)) validIds.add(id);
            }
        }
        String rawScope = node.path("scope").asText("all").trim().toLowerCase(Locale.ROOT);
        String scope = ("hosts".equals(rawScope) && !validIds.isEmpty()) ? AlertRule.SCOPE_HOSTS : AlertRule.SCOPE_ALL;
        String targetIds = AlertRule.SCOPE_HOSTS.equals(scope)
            ? validIds.stream().map(String::valueOf).collect(Collectors.joining(","))
            : null;

        String name = node.path("name").asText("").trim();
        if (name.isEmpty()) {
            name = defaultRuleName(metric, priority);
        }
        if (name.length() > 64) {
            name = name.substring(0, 64);
        }

        String reason = node.path("reason").asText("").trim();
        if (reason.isEmpty()) {
            reason = "已结合当前主机监控基线与已有规则生成推荐阈值，保存前可按实际业务微调。";
        }

        return new DraftResponse(
            name, metric, comparator, threshold, durationCount, priority, level,
            scope, targetIds, 1, reason, baselines.size());
    }

    static String extractJsonObject(String text) {
        if (text == null) return "";
        String s = text.trim();
        if (s.startsWith("```")) {
            int firstNl = s.indexOf('\n');
            if (firstNl > 0) s = s.substring(firstNl + 1);
            int fenceEnd = s.lastIndexOf("```");
            if (fenceEnd >= 0) s = s.substring(0, fenceEnd);
            s = s.trim();
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return s.substring(start, end + 1);
        }
        return s;
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String fallback) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return allowed.contains(s) ? s : fallback;
    }

    private static String normalizeUpperEnum(String raw, Set<String> allowed, String fallback) {
        String s = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        return allowed.contains(s) ? s : fallback;
    }

    private static double defaultThreshold(String metric) {
        return switch (metric) {
            case AlertRule.METRIC_DISK -> 85.0;
            case AlertRule.METRIC_MEM -> 85.0;
            case AlertRule.METRIC_LOAD -> 4.0;
            default -> 85.0;
        };
    }

    private static String defaultRuleName(String metric, String priority) {
        String label = switch (metric) {
            case AlertRule.METRIC_MEM -> "内存使用率偏高";
            case AlertRule.METRIC_DISK -> "磁盘使用率预警";
            case AlertRule.METRIC_LOAD -> "系统负载偏高";
            default -> "CPU 使用率偏高";
        };
        return "P0".equals(priority) || "P1".equals(priority) ? label + "（严重）" : label;
    }

    private static Double peakOf(List<HostMetric> list, java.util.function.Function<HostMetric, Double> fn) {
        Double max = null;
        for (HostMetric m : list) {
            Double v = fn.apply(m);
            if (v != null && (max == null || v > max)) max = v;
        }
        return max == null ? null : round1(max);
    }

    private static Double peakOf2(List<HostMetric> list, java.util.function.Function<HostMetric, Double> fn) {
        Double max = null;
        for (HostMetric m : list) {
            Double v = fn.apply(m);
            if (v != null && (max == null || v > max)) max = v;
        }
        return max == null ? null : round2(max);
    }

    private static Double round1(Double v) {
        return v == null ? null : Math.round(v * 10.0) / 10.0;
    }

    private static Double round2(Double v) {
        return v == null ? null : Math.round(v * 100.0) / 100.0;
    }

    private static String fmtPct(Double v) {
        return v == null ? "—" : v + "%";
    }

    private static String fmtNum(Double v) {
        return v == null ? "—" : String.valueOf(v);
    }

    private static double parseDoubleOrDefault(String s, double fallback) {
        try { return Double.parseDouble(s.trim()); } catch (RuntimeException e) { return fallback; }
    }

    private static int parseIntOrDefault(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (RuntimeException e) { return fallback; }
    }

    private static long parseLongOrZero(String s) {
        try { return Long.parseLong(s.trim()); } catch (RuntimeException e) { return 0L; }
    }

    private record HostBaseline(
        Long hostId, String hostName, Integer cpuCores,
        Double cpuLatest, Double cpuPeak,
        Double memLatest, Double memPeak,
        Double diskLatest,
        Double load1Latest, Double load1Peak,
        int sampleCount
    ) {}

    public static class DraftRequest {
        private String prompt;
        private String metric;
        private List<Long> hostIds;

        public String getPrompt() { return prompt; }
        public void setPrompt(String prompt) { this.prompt = prompt; }
        public String getMetric() { return metric; }
        public void setMetric(String metric) { this.metric = metric; }
        public List<Long> getHostIds() { return hostIds; }
        public void setHostIds(List<Long> hostIds) { this.hostIds = hostIds; }
    }

    public record DraftResponse(
        String name,
        String metric,
        String comparator,
        Double threshold,
        Integer durationCount,
        String priority,
        String level,
        String scope,
        String targetIds,
        Integer enabled,
        String reason,
        int analyzedHosts
    ) {}
}
