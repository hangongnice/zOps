package com.aiops.managed.disk;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析 {@code lsblk -J} 的 JSON 输出。
 *
 * <p>用 JSON 而不是 {@code -P} 的键值对：盘型号里带空格、挂载点里有特殊字符时，
 * 行式输出都要靠猜分隔符，JSON 不用。解析失败一律返回空列表 ——
 * 拿不到布局时，页面显示「没读到」，而不是拿半截数据去拼分区操作。
 */
final class LsblkParser {

    private LsblkParser() {}

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static List<DiskManagedService.DiskInfo> parse(String json) {
        List<DiskManagedService.DiskInfo> out = new ArrayList<>();
        String text = json == null ? "" : json.trim();
        if (text.isEmpty() || !text.startsWith("{")) {
            return out;
        }
        try {
            JsonNode root = MAPPER.readTree(text);
            JsonNode devices = root.path("blockdevices");
            if (!devices.isArray()) {
                return out;
            }
            for (JsonNode d : devices) {
                String type = text(d, "type");
                // 顶层只关心整盘（disk），loop / rom 之类不参与分区管理
                if (!"disk".equals(type)) {
                    continue;
                }
                out.add(new DiskManagedService.DiskInfo(
                    text(d, "name"),
                    num(d, "size"),
                    type,
                    text(d, "fstype"),
                    text(d, "mountpoint"),
                    text(d, "pttype"),
                    text(d, "model"),
                    children(d.path("children"))));
            }
        } catch (Exception ignored) {
            // 解析失败按「没读到」处理
            return new ArrayList<>();
        }
        return out;
    }

    private static List<DiskManagedService.Child> children(JsonNode arr) {
        List<DiskManagedService.Child> out = new ArrayList<>();
        if (!arr.isArray()) {
            return out;
        }
        for (JsonNode c : arr) {
            out.add(new DiskManagedService.Child(
                text(c, "name"), num(c, "size"), text(c, "fstype"), text(c, "mountpoint")));
            // 一层的够用：分区下面再穿（LVM）不影响「这块盘有没有分区」的判断
        }
        return out;
    }

    /** lsblk 的字段可能是 null（JSON null），统一成空串，省得每个调用点判空。 */
    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? "" : v.asText("");
    }

    private static long num(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) {
            return 0;
        }
        if (v.isNumber()) {
            return v.asLong();
        }
        try {
            return Long.parseLong(v.asText("0").trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
