package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 点将：根据问题里出现的线索挑 2~4 个智能体。
 *
 * <p>第一版用关键词规则而不是让模型自己选 —— 规则可解释、可测试，
 * 而且不会因为模型抽风把不相关的专家拉进来浪费 token。
 */
@Component
public class PanelPlanner {

    private static final int MIN_ROLES = 2;
    private static final int MAX_ROLES = 4;

    private final AgentRoleRegistry registry;

    public PanelPlanner(AgentRoleRegistry registry) {
        this.registry = registry;
    }

    public PanelPlan plan(String question, TaskMode mode) {
        return plan(question, mode, List.of());
    }

    /**
     * 点将。用户在前端点名了专家时优先按点名来 —— 之前前端只传了"开智能体团队"
     * 这个开关，选中的专家从未到达后端，用户选了谁都没用。
     */
    public PanelPlan plan(String question, TaskMode mode, List<String> preferredKeys) {
        List<AgentRole> chosen = pickPreferred(preferredKeys, mode);
        if (!chosen.isEmpty()) {
            return new PanelPlan(chosen, "按你召唤的专家派出：" + names(chosen));
        }
        String q = question == null ? "" : question.toLowerCase(Locale.ROOT);
        if (mode == TaskMode.MATERIAL) return new PanelPlan(List.of(), "材料解读不调用专家");
        List<String> hits = new ArrayList<>();
        if (mode == TaskMode.DEPLOY || mode == TaskMode.DIAGNOSE) {
            hits = mode == TaskMode.DEPLOY ? deployHits(q) : diagnoseHits(q);
        }
        List<AgentRole> roles = pick(hits, mode);
        return new PanelPlan(roles, describe(hits, roles, mode));
    }

    /** 按 key 取名片；不存在时返回空。 */
    public Optional<AgentRole> roleByKey(String key) {
        return key == null || key.isBlank() ? Optional.empty() : registry.byKey(key.trim());
    }

    /** 点名专家：只保留当前任务方向可用的名片，去重后最多 MAX_ROLES 位。 */
    List<AgentRole> pickPreferred(List<String> keys, TaskMode mode) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        List<AgentRole> out = new ArrayList<>();
        int examined = 0;
        for (String key : keys) {
            if (out.size() >= MAX_ROLES || ++examined > MAX_ROLES * 5) {
                break;
            }
            if (key == null || key.isBlank()) {
                continue;
            }
            registry.byKey(key.trim())
                .filter(r -> r.appliesTo() == mode)
                .filter(r -> !out.contains(r))
                .ifPresent(out::add);
        }
        return out;
    }

    private static String names(List<AgentRole> roles) {
        return roles.stream().map(AgentRole::name).reduce((a, b) -> a + "、" + b).orElse("");
    }

    // 优先匹配名片里的完整业务词。英文词按边界匹配，避免 SPA、VPN 等短词撞上别的单词。
    private static boolean asciiWord(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
    }

    private static boolean matches(String text, String term) {
        for (int i = text.indexOf(term); i >= 0; i = text.indexOf(term, i + 1)) {
            int end = i + term.length();
            if (asciiWord(term.charAt(0)) && i > 0 && asciiWord(text.charAt(i - 1))) continue;
            if (asciiWord(term.charAt(term.length() - 1)) && end < text.length() && asciiWord(text.charAt(end))) continue;
            return true;
        }
        return false;
    }

    private List<String> specific(String q, TaskMode mode) {
        record Match(String key, int length) {}
        return registry.forTask(mode).stream()
            .map(role -> new Match(role.key(), role.autoMatch().stream()
                .map(word -> word.toLowerCase(Locale.ROOT))
                .filter(word -> matches(q, word))
                .mapToInt(String::length).max().orElse(0)))
            .filter(match -> match.length() > 0)
            .sorted(Comparator.comparingInt(Match::length).reversed())
            .map(Match::key).toList();
    }

    private List<String> diagnoseHits(String q) {
        Set<String> hits = new LinkedHashSet<>();
        boolean cluster = hasAny(q, "kubernetes", "k8s", "k3s");
        if (q.contains("endpointslice") || cluster && hasAny(q, "service", "服务端口", "后端", "端点"))
            hits.add("k8s-service");
        if (cluster && hasAny(q, "节点", "加入", "notready")) hits.add("k8s-node");
        if (cluster && hasAny(q, "pod", "deployment", "副本", "发布", "重启")) hits.add("k8s-workload");
        hits.addAll(specific(q, TaskMode.DIAGNOSE));
        if (cluster || matches(q,"pod")) hits.add("container");
        if (q.contains("白屏")) hits.add("fullstack");
        // 泛症状只填剩余名额，不能抢走已经命中的专长。
        if (hasAny(q, "网络", "端口", "超时", "ping", "访问", "打不开", "不通", "连接失败", "无法连接")) hits.add("network");
        if (hasAny(q, "磁盘", "负载", "卡顿", "慢", "空间", "死机", "宕机")) hits.add("system");
        if (hasAny(q, "查询", "连接数", "主从", "锁等待")) hits.add("database");
        if (hasAny(q, "登录", "攻击", "安全", "提权", "挖矿")) hits.add("security");
        if (hasAny(q, "服务", "进程", "启动", "配置", "java", "重启", "应用")) hits.add("app");
        if (hits.size() == 1) hits.add(companion(hits.iterator().next()));
        return List.copyOf(hits);
    }

    /** 只有一个直接命中时才补相邻方向。用户明确点名的名单原样保留。 */
    private static String companion(String key) {
        return switch (key) {
            case "backup", "system" -> "storage";
            case "storage", "performance" -> "system";
            case "certificate", "frontend" -> "website";
            case "website" -> "frontend";
            case "vpn", "firewall" -> "routing";
            case "routing", "dns-lb", "k8s-service" -> "network";
            case "network" -> "routing";
            case "database", "middleware" -> "performance";
            case "ai-agent", "mobile", "miniprogram", "fullstack" -> "api";
            case "api" -> "backend";
            case "security", "app", "backend", "k8s-node" -> "logs";
            case "logs", "container" -> "app";
            case "k8s-workload" -> "container";
            case "qa" -> "product";
            default -> "qa";
        };
    }

    private List<String> deployHits(String q) {
        // 四个席位中始终保留安全评审和交付验收。空间不足时先让出通用架构席位。
        var hits = new LinkedHashSet<String>();
        if (hasAny(q, "全栈", "前后端")) hits.add("deploy-fullstack");
        for (String key : specific(q, TaskMode.DEPLOY)) {
            if (key.equals("deploy-security") || key.equals("deploy-ops")
                    || hits.stream().filter(PanelPlanner::specialist).count() < 2) hits.add(key);
        }
        if (hits.stream().filter(PanelPlanner::specialist).count() < 2) hits.add("architect");
        hits.add("deploy-security");
        hits.add("deploy-ops");
        return List.copyOf(hits);
    }

    private static boolean specialist(String key) {
        return !key.equals("deploy-security") && !key.equals("deploy-ops");
    }

    private List<AgentRole> pick(List<String> hits, TaskMode mode) {
        List<AgentRole> roles = new ArrayList<>();
        for (String key : hits) {
            if (roles.size() >= MAX_ROLES) {
                break;
            }
            registry.byKey(key).filter(role -> role.appliesTo() == mode).ifPresent(roles::add);
        }
        if (roles.size() < MIN_ROLES) {
            // 命中太少时按任务类型的默认组合补齐
            List<String> fallback = mode == TaskMode.DEPLOY
                ? List.of("architect", "deploy-ops")
                : List.of("network", "system");
            for (String key : fallback) {
                if (roles.size() >= MIN_ROLES) {
                    break;
                }
                Optional<AgentRole> r = registry.byKey(key);
                if (r.isPresent() && !roles.contains(r.get())) {
                    roles.add(r.get());
                }
            }
        }
        return roles;
    }

    private String describe(List<String> hits, List<AgentRole> roles, TaskMode mode) {
        if (roles.isEmpty()) {
            return "没有可用的专家名片";
        }
        String names = roles.stream().map(AgentRole::name).reduce((a, b) -> a + "、" + b).orElse("");
        if (hits.isEmpty()) {
            return "没有识别到明显的方向线索，按" +
                (mode == TaskMode.DEPLOY ? "部署常规" : "常见排查") + "默认派出：" + names;
        }
        return "根据问题中的线索派出：" + names;
    }

    private static boolean hasAny(String text, String... needles) {
        for (String n : needles) {
            if (text.contains(n)) {
                return true;
            }
        }
        return false;
    }
}
