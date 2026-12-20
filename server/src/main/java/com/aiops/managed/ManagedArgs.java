package com.aiops.managed;

import com.aiops.common.BizException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 受控写操作的参数校验与 shell 引号。
 *
 * <p>这个类的每个方法都是「不接受坏输入」的最后一关。写操作的能力来自
 * 「服务端按模板拼命令」，所以这里的判漏一条，就等于在目标机上多一条命令注入路径。
 *
 * <p>规则一律用**白名单**，不用黑名单：名字只允许 {@code [a-zA-Z0-9._-]}，
 * 路径拒绝 {@code ..} 与换行。黑名单永远会漏（编码、大小写、Unicode 同形字）。
 */
public final class ManagedArgs {

    private ManagedArgs() {}

    /** 资源名（站点名、环境名、共享名）：字母数字与 {@code . _ -}，1~64 位。 */
    private static final Pattern NAME = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");

    /** 域名：标准主机名，允许通配符前缀 {@code *.}。 */
    private static final Pattern DOMAIN =
        Pattern.compile("^(\\*\\.)?([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,63}$");

    /** 绝对路径：只允许这些字符，且不能含 {@code ..}。 */
    private static final Pattern ABS_PATH = Pattern.compile("^/[A-Za-z0-9._/@+-]*$");

    /** 端口：1~65535。 */
    public static int port(Integer port, String label) {
        if (port == null || port < 1 || port > 65535) {
            throw new BizException(400, label + "必须在 1~65535 之间");
        }
        return port;
    }

    /** 资源名。 */
    public static String name(String raw, String label) {
        String v = trim(raw);
        if (!NAME.matcher(v).matches()) {
            throw new BizException(400, label + "只能用字母、数字、点、下划线和短横线，且以字母或数字开头（1~64 位）");
        }
        return v;
    }

    /** 域名，允许 {@code *.example.com} 这种通配。 */
    public static String domain(String raw) {
        String v = trim(raw).toLowerCase(Locale.ROOT);
        if (!DOMAIN.matcher(v).matches()) {
            throw new BizException(400, "域名格式不对，示例：example.com 或 *.example.com");
        }
        return v;
    }

    /** 绝对路径。拒绝 {@code ..}、换行、空格与 shell 元字符。 */
    public static String absPath(String raw, String label) {
        String v = trim(raw);
        if (v.isEmpty()) {
            throw new BizException(400, label + "不能为空");
        }
        if (v.contains("..")) {
            throw new BizException(400, label + "不能包含 ..");
        }
        if (!ABS_PATH.matcher(v).matches()) {
            throw new BizException(400, label + "必须以 / 开头，且只能含字母、数字、点、下划线、@、加号、短横线和斜杠");
        }
        return v.replaceAll("/{2,}", "/");
    }

    /** 挂载点：比普通绝对路径更严，不允许 @ 与 +（挂载点极少需要）。 */
    public static String mountPoint(String raw) {
        String v = absPath(raw, "挂载点");
        if (!v.matches("^/[A-Za-z0-9._/-]*$")) {
            throw new BizException(400, "挂载点只能含字母、数字、点、下划线和斜杠");
        }
        if (v.length() > 1 && v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    /** 单行文本（备注、说明）：去掉换行与控制字符，限制长度。 */
    public static String line(String raw, String label, int maxLen) {
        String v = raw == null ? "" : raw.replaceAll("[\\r\\n\\t]", " ").trim();
        if (v.length() > maxLen) {
            throw new BizException(400, label + "最多 " + maxLen + " 个字符");
        }
        return v;
    }

    /**
     * 把参数包成单引号形式，供 shell 使用。
     *
     * <p>所有走 {@link ManagedExecutor} 的命令，只要含用户给的字符串，都必须过这个方法。
     * 单引号里的内容 shell 不做任何展开，唯一的转义点是单引号本身：
     * 写成 {@code '\''}（结束、转义、再开始）。
     */
    public static String quote(String raw) {
        String v = raw == null ? "" : raw;
        return "'" + v.replace("'", "'\\''") + "'";
    }

    /** 从一组固定选项里取值，不在集合里就拒绝。 */
    public static String oneOf(String raw, String label, String... allowed) {
        String v = trim(raw).toLowerCase(Locale.ROOT);
        for (String a : allowed) {
            if (a.equalsIgnoreCase(v)) {
                return a;
            }
        }
        throw new BizException(400, label + "只能是：" + String.join(" / ", allowed));
    }

    /** 校验磁盘设备名：只接受 {@code /dev/sdX}、{@code /dev/nvmeXnY}、{@code /dev/vdX}、{@code /dev/xvdX}。 */
    public static String blockDevice(String raw) {
        String v = trim(raw);
        if (!v.matches("^/dev/(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+|mmcblk[0-9]+)$")) {
            throw new BizException(400, "只支持整块磁盘设备名，例如 /dev/sdb、/dev/nvme0n1（不接受分区名）");
        }
        return v;
    }

    /**
     * 同 {@link #blockDevice}，但额外允许分区名（挂载时要用）。
     *
     * <p>分区名的规则是「整盘名 + 数字」或「nvme/mmcblk 整盘名 + p + 数字」：
     * {@code sdb1}、{@code vda2}、{@code nvme0n1p1}、{@code mmcblk0p1}。
     * <b>不</b>允许 LVM / dm / mapper 路径 —— 那些不是「一块可以被分区的盘」，
     * 挂载它们有别的语义，不在本模块范围内。
     */
    public static String blockDeviceAllowPartition(String raw) {
        String v = trim(raw);
        if (v.matches("^/dev/(sd[a-z]+|vd[a-z]+|xvd[a-z]+|nvme[0-9]+n[0-9]+|mmcblk[0-9]+)$")) {
            return v;
        }
        if (v.matches("^/dev/(sd[a-z]+|vd[a-z]+|xvd[a-z]+)[0-9]+$")) {
            return v;
        }
        if (v.matches("^/dev/(nvme[0-9]+n[0-9]+|mmcblk[0-9]+)p[0-9]+$")) {
            return v;
        }
        throw new BizException(400,
            "只支持 /dev/sdb1、/dev/nvme0n1p1 这类分区名（不接受 LVM 与 mapper 路径）");
    }

    private static String trim(String raw) {
        return raw == null ? "" : raw.trim();
    }
}
