package com.aiops.alert;

import com.aiops.common.BizException;
import java.util.Locale;
import java.util.Set;

public enum AlertPriority {
    P0("紧急"), P1("严重"), P2("警告"), P3("提示");
    public static final Set<String> FILTERS = Set.of("P0","P1","P2","P3","warning","critical");
    private final String label;
    AlertPriority(String label) { this.label=label; }
    public String label() { return label; }
    public String level() { return this==P0 || this==P1 ? "critical" : "warning"; }
    public static AlertPriority parse(String text) {
        try { return valueOf(text.strip().toUpperCase(Locale.ROOT)); }
        catch (RuntimeException bad) { throw new BizException(400,"事故等级应为 P0、P1、P2 或 P3"); }
    }
    public static AlertPriority of(String priority,String level) {
        return priority==null || priority.isBlank() ? ("critical".equals(level) ? P1 : P2) : parse(priority);
    }
    public static String condition(String comparator) {
        if (comparator==null) return "阈值";
        return switch (comparator) { case "lt" -> "低于"; case "le" -> "低于或等于"; case "ge" -> "高于或等于"; case "gt" -> "高于"; default -> "阈值"; };
    }
}
