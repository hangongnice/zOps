package com.aiops.firewall;

import java.util.List;

/** 防火墙页的数据：规则表 + 开关状态。 */
public final class FirewallModels {

    private FirewallModels() {
    }

    /**
     * 一条 INPUT 规则。
     *
     * @param num     链内序号（{@code iptables -L INPUT --line-numbers} 的编号，从 1 开始）
     * @param spec    {@code -A INPUT ...} 去掉前缀后的原文，删除时按它精确匹配，避免序号错位删错规则
     * @param managed 是否带 aiops-managed 标记（只有这类规则允许从平台删除）
     */
    public record Rule(int num, String protocol, String source, String port,
                       String action, String comment, boolean managed, String spec) {
    }

    /**
     * 一条端口转发（DNAT + 对应的 MASQUERADE）。
     *
     * @param preSpec  PREROUTING 规则原文，删除时按它精确匹配
     * @param postSpec POSTROUTING 规则原文；老规则可能没有对应条目，此时为空串
     */
    public record Forward(int srcPort, String protocol, String destIp, int destPort,
                          String preSpec, String postSpec) {
    }

    public record State(Long hostId, String hostName, String engine, boolean available,
                        String policy, List<Rule> rules, List<Forward> forwards,
                        boolean ipForward, boolean icmpDisabled,
                        boolean dockerPresent, boolean ufwActive, String note,
                        List<String> dockerUserRules, List<String> publishedPorts, String revision) {
    }
}
