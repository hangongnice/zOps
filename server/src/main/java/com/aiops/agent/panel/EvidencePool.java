package com.aiops.agent.panel;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 会诊共享的证据池：主持人采集的真实命令输出。
 *
 * <p>只在主持人一侧写入（智能体只能提要求），所以天然串行、不需要复杂锁；
 * 仍用 synchronized 兜底，避免未来并行补查时出问题。
 */
public class EvidencePool {

    /** 单条证据。tag 用于投喂时只给相关切片，hostId 标明是在哪台机器上采到的。 */
    public record Evidence(String command, String output, Set<String> tags, Instant at,
                           Long hostId) {
    }

    private static final int DEFAULT_MAX_CHARS = 6000;

    private final List<Evidence> items = new ArrayList<>();

    public synchronized void add(String command, String output) {
        add(command, output, null);
    }

    public synchronized void add(String command, String output, Long hostId) {
        add(command, output, hostId, Set.of());
    }

    /** 由编排器标明请求者。同一命令可同时被多个专家请求。 */
    synchronized void add(String command, String output, Long hostId, Set<String> requestedBy) {
        String cmd = command == null ? "" : command.trim();
        if (cmd.isEmpty()) {
            return;
        }
        // 历史 transcript 可能来自旧版本，进入专家提示词前同样处理。
        String out = output == null ? "" : com.aiops.audit.AuditQueryService.redactOnly(output);
        Set<String> tags = new LinkedHashSet<>(tagsOf(cmd));
        requestedBy.forEach(key -> tags.add("request:" + key));
        items.removeIf(e -> java.util.Objects.equals(hostId, e.hostId()) && cmd.equals(e.command()));
        items.add(new Evidence(cmd, out, Set.copyOf(tags), Instant.now(), hostId));
    }

    public synchronized int size() {
        return items.size();
    }

    public synchronized List<Evidence> all() {
        return List.copyOf(items);
    }

    public synchronized List<Evidence> byTag(String tag) {
        return items.stream().filter(e -> e.tags().contains(tag)).toList();
    }

    public synchronized String render(String tag, int maxChars) {
        return renderFor(tag, List.of(tag), maxChars);
    }

    public synchronized String renderFor(AgentRole role) {
        return renderFor(role.key(), role.evidenceTags(), DEFAULT_MAX_CHARS);
    }

    private String renderFor(String key, List<String> wanted, int maxChars) {
        String requested = "request:" + key;
        List<Evidence> hit = items.stream()
            .filter(e -> e.tags().contains(requested) || e.tags().contains(key)
                || wanted.stream().anyMatch(e.tags()::contains))
            .toList();
        // 通用记录只能补充信息，不能让本来可见的相关记录消失。
        if (hit.isEmpty()) return pack(items, maxChars);
        List<Evidence> selected = new ArrayList<>(hit);
        for (Evidence e : items) {
            if (e.tags().contains("all") && !hit.contains(e)) selected.add(e);
        }
        // pack 从尾部保留。本轮本人补查 > 同领域证据 > 通用补充；同级内保留最近的。
        selected.sort(Comparator.<Evidence>comparingInt(e -> e.tags().contains(requested) ? 2
            : e.tags().contains("all") ? 0 : 1).thenComparing(Evidence::at));
        return pack(selected, maxChars);
    }

    public synchronized String render(String tag) {
        return render(tag, DEFAULT_MAX_CHARS);
    }

    public synchronized String renderAll(int maxChars) {
        return pack(items, maxChars);
    }

    /** 先按优先级分配预算，输出时恢复时间顺序；收录时间仅用于排序。 */
    private static String pack(List<Evidence> list, int maxChars) {
        if (list.isEmpty() || maxChars <= 0) return "";
        int limit = Math.max(320, maxChars / Math.min(10, list.size()));
        List<Evidence> chosen = new ArrayList<>();
        int left = maxChars;
        for (int i = list.size() - 1; i >= 0; i--) {
            Evidence e = list.get(i);
            String header = "$ " + (e.hostId() == null ? "" : "[host " + e.hostId() + "] ")
                + com.aiops.audit.AuditQueryService.redactOnly(e.command()) + "\n";
            int room = Math.min(left, limit);
            if (room < 48 && !chosen.isEmpty()) break;
            String block = header + e.output() + "\n";
            if (block.length() > room) {
                String suffix = "…（已截断）\n";
                block = block.substring(0, Math.max(0, room - suffix.length())) + suffix;
            }
            left -= block.length();
            chosen.add(new Evidence(e.command(), block, e.tags(), e.at(), e.hostId()));
        }
        chosen.sort(Comparator.comparing(Evidence::at));
        StringBuilder out = new StringBuilder();
        if (chosen.size() < list.size()) out.append("（省略 ").append(list.size() - chosen.size()).append(" 条证据）\n");
        chosen.forEach(e -> out.append(e.output()));
        return out.toString();
    }

    /** 按命令关键词推断证据归属，一条证据可以同时属于多个方向。 */
    static Set<String> tagsOf(String command) {
        String c = command.toLowerCase(Locale.ROOT);
        Set<String> tags = new LinkedHashSet<>();
        if (containsAny(c, "ss ", "netstat", "ping", "dig ", "nslookup", "traceroute",
            "curl", "wget", "iptables", "firewall", "ufw", "ip addr", "ip route", "nc ")) {
            tags.add("network");
        }
        if (containsAny(c, "df ", "free", "top", "uptime", "dmesg", "vmstat", "iostat",
            "du ", "ps ", "lscpu", "cat /proc/meminfo", "ulimit")) {
            tags.add("system");
        }
        if (containsAny(c, "mysql", "mysqld", "mariadb", "postgres", "psql", "redis",
            "mongo", "innodb", "show processlist", "show slave", "show replica")) {
            tags.add("database");
        }
        if (containsAny(c, "last", "who", "sudo", "auth.log", "secure", "passwd",
            "shadow", "crontab", "sshd")) {
            tags.add("security");
        }
        if (containsAny(c, "systemctl", "journalctl", "nginx", "docker ps", "docker logs",
            "ps -ef", "ps aux", "ls -l", "cat /etc")) {
            tags.add("app");
        }
        if (containsAny(c, "docker ", "podman ", "containerd", "crictl ")) tags.add("container");
        if (containsAny(c, "kubectl", "kubelet", "k3s", "endpointslice")) tags.add("kubernetes");
        if (containsAny(c, "mount", "lsblk", "iostat", "findmnt", "inode")) tags.add("storage");
        if (containsAny(c, "dig ", "nslookup", "resolv", "getent hosts")) tags.add("dns");
        if (containsAny(c, "ip route", "ip rule", "traceroute", "tracepath")) tags.add("routing");
        if (containsAny(c, "firewall", "iptables", "ufw", "nft ")) tags.add("firewall");
        if (containsAny(c, "vpn", "wireguard", "ipsec")) tags.add("vpn");
        if (containsAny(c, "openssl", "x509", "certificate", "https:")) tags.add("tls");
        if (containsAny(c, "curl ", "wget ", "httpd", "caddy")) tags.add("web");
        if (containsAny(c, "/api/", "http status", "openapi")) tags.add("api");
        if (containsAny(c, "journalctl", "logrotate", " logs ", "access.log")) tags.add("logs");
        if (containsAny(c, "kafka", "rabbitmq", "redis", "memcached")) tags.add("middleware");
        if (containsAny(c, "backup", "snapshot", "restore")) tags.add("backup");
        if (containsAny(c, "metrics", "prometheus", "grafana", "alertmanager")) tags.add("monitor");
        if (containsAny(c, "deploy", "release", "jenkins", "artifact")) tags.add("release");
        if (containsAny(c, "dist/", "index.html", "assets/", "vite")) tags.add("frontend");
        if (containsAny(c, "git ", "pom.xml", "package.json")) tags.add("code");
        if (containsAny(c, "junit", "vitest", "surefire", "pytest")) tags.add("test");
        if (containsAny(c, "llm", "model", "agent")) tags.add("ai");
        if (containsAny(c, "feedback", "analytics", "experience")) tags.add("product");
        if (tags.isEmpty()) {
            // 认不出来的命令对所有方向都有参考价值
            tags.add("all");
        }
        return Set.copyOf(tags);
    }

    private static boolean containsAny(String text, String... needles) {
        for (String n : needles) {
            if (text.contains(n)) {
                return true;
            }
        }
        return false;
    }
}
