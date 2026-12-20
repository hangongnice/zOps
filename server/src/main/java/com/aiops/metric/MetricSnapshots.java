package com.aiops.metric;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.TreeMap;

/**
 * 按设备的累计计数快照：采集时序列化成 JSON 存进 host_metric，查询时再解析回来。
 *
 * <p>为什么存 JSON 而不是原始 /proc 文本：原始 /proc/diskstats 一行有十几个字段、
 * 每台主机每 10 秒一份，存下来十倍大且没有查询场景；这里只留「设备名 → 累计字节/次数」。
 *
 * <p>磁盘只保留整盘（/sys/block 下的名字），分区不单独计：分区与整盘在
 * /proc/diskstats 里各占一行，两份都算会让总量翻倍。
 *
 * <p>解析有界：设备数有上限，坏 JSON 只影响按设备筛选，整体曲线仍可用。
 */
final class MetricSnapshots {

    private MetricSnapshots() {}

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一次最多认多少台设备；与采集端的上限一致。 */
    static final int MAX_DEVICES = MetricDeviceParsers.MAX_DEVICES;

    /** 网卡 → [累计收字节, 累计发字节]。 */
    static Map<String, long[]> parseNet(String json) {
        Map<String, long[]> out = new TreeMap<>();
        JsonNode root = read(json);
        if (root == null) {
            return out;
        }
        for (var e : root.properties()) {
            if (out.size() >= MAX_DEVICES) {
                break;
            }
            JsonNode v = e.getValue();
            if (v != null && v.get("rx") != null && v.get("tx") != null) {
                long rx = v.get("rx").asLong();
                long tx = v.get("tx").asLong();
                if (rx < 0 || tx < 0) {
                    continue;
                }
                out.put(e.getKey(), new long[]{rx, tx});
            }
        }
        return out;
    }

    /** 整盘 → [读字节, 写字节, 读次数, 写次数]。 */
    static Map<String, long[]> parseDisk(String json) {
        Map<String, long[]> out = new TreeMap<>();
        JsonNode root = read(json);
        if (root == null) {
            return out;
        }
        for (var e : root.properties()) {
            if (out.size() >= MAX_DEVICES) {
                break;
            }
            JsonNode v = e.getValue();
            if (v != null && v.get("rb") != null && v.get("wb") != null) {
                long rb = v.get("rb").asLong();
                long wb = v.get("wb").asLong();
                long reads = v.get("rc") == null ? 0L : v.get("rc").asLong();
                long writes = v.get("wc") == null ? 0L : v.get("wc").asLong();
                if (rb < 0 || wb < 0 || reads < 0 || writes < 0) {
                    continue;
                }
                out.put(e.getKey(), new long[]{rb, wb, reads, writes});
            }
        }
        return out;
    }

    static String netJson(Map<String, long[]> nics) {
        return write(nics, Map.of("rx", 0, "tx", 1));
    }

    static String diskJson(Map<String, long[]> disks) {
        return write(disks, Map.of("rb", 0, "wb", 1, "rc", 2, "wc", 3));
    }

    private static String write(Map<String, long[]> values, Map<String, Integer> fields) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        ObjectNode root = MAPPER.createObjectNode();
        values.forEach((name, nums) -> {
            ObjectNode item = root.putObject(name);
            fields.forEach((field, index) -> {
                if (nums.length > index) {
                    item.put(field, nums[index]);
                }
            });
        });
        return MAPPER.writeValueAsString(root);
    }

    private static JsonNode read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            return root != null && root.isObject() ? root : null;
        } catch (RuntimeException e) {
            // 老记录/手工改坏的 JSON 只影响按设备筛选，整体曲线仍可用
            return null;
        }
    }

    /** {@code a} 与 {@code b} 的设备名集合是否完全一致；用于判定速率能否跨样本计算。 */
    static boolean sameDevices(Map<String, long[]> a, Map<String, long[]> b) {
        return a.keySet().equals(b.keySet());
    }
}
