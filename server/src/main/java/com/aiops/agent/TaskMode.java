package com.aiops.agent;

/** 一次会话的任务定位：排查（只读优先）或部署（允许变更）。 */
public enum TaskMode {
    DIAGNOSE("DIAGNOSE"),
    DEPLOY("DEPLOY"),
    MATERIAL("MATERIAL");

    private final String wire;

    TaskMode(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public static TaskMode fromWire(String s) {
        if (s == null) {
            return DIAGNOSE;
        }
        for (TaskMode m : values()) {
            if (m.wire.equalsIgnoreCase(s.trim())) {
                return m;
            }
        }
        return DIAGNOSE;
    }
}
