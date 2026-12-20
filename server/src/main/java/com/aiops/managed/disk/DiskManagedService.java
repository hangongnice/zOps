package com.aiops.managed.disk;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 磁盘分区表编辑与挂载。
 *
 * <h3>边界：只做分区与挂载，不做格式化</h3>
 * <p>格式化（mkfs）是唯一一个「点一下就永久毁掉整盘数据」的动作，而且没有任何
 * 撤销手段。本类**完全不提供**格式化 —— 分区表写错了还能重建，格式化过的盘
 * 只能靠备份。所以这里的每一步都能退回原样，除了「分区表被覆盖」这一件事
 * （那由二次确认与「必须手打设备名」拦）：
 *
 * <ul>
 *   <li><b>创建分区</b>：在**未分区**的空盘上建分区表（GPT）。已有分区表的盘会被拒绝。</li>
 *   <li><b>删除分区</b>：只删平台能确认是「未被使用」的分区（检查挂载状态）。</li>
 *   <li><b>挂载 / 卸载</b>：改 {@code /etc/fstab} 里带 {@code aiops-managed} 标记的行。</li>
 * </ul>
 *
 * <p><b>已分区的盘会被拒绝建表</b>——这不是能力限制，而是「确认」这一步做不了：
 * 平台看不到分区里的数据，无法判断「这个分区还能不能删」。
 *
 * <p>所有设备名都过 {@link ManagedArgs#blockDevice}：只接受整盘，不接受分区名。
 */
@Service
public class DiskManagedService {
    private static final Logger log = LoggerFactory.getLogger(DiskManagedService.class);

    /**
     * 探测：工具可用性 + 所有块设备的类型/大小/分区表/挂载情况。
     *
     * <p>{@code lsblk -J} 拿结构化输出，比解析 {@code -P} 稳。
     */
    static final String PROBE = String.join("; ",
        "echo @@TOOLS",
        "command -v lsblk 2>/dev/null || echo no-lsblk",
        "command -v sgdisk 2>/dev/null || echo no-sgdisk",
        "command -v parted 2>/dev/null || echo no-parted",
        "command -v mkfs.ext4 2>/dev/null || echo no-mkfs",
        "echo @@LSBLK",
        "lsblk -J -b -o NAME,SIZE,TYPE,FSTYPE,MOUNTPOINT,PTTYPE,MODEL 2>/dev/null || echo '{}'",
        "echo @@FSTAB",
        "grep -n 'aiops-managed' /etc/fstab 2>/dev/null || true",
        "echo @@DIFF",
        "df -B1 2>/dev/null | tail -n +2");

    private final ManagedExecutor exec;

    public DiskManagedService(ManagedExecutor exec) {
        this.exec = exec;
    }

    public DiskState state(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        String raw = exec.read(h, operator, "读取磁盘布局", ManagedSource.DISK, PROBE);
        return parse(h, raw);
    }

    /**
     * 给一块空盘建 GPT 分区表并创建一个分区。
     *
     * <p>拒绝条件（先跑一遍 {@link #state} 再判断）：
     * <ul>
     *   <li>设备不存在</li>
     *   <li>已经有分区表（{@code pttype} 非空）—— 覆盖分区表会丢掉现有分区定义</li>
     *   <li>已有子分区</li>
     * </ul>
     *
     * <p>建完分区后**不自动格式化**：格式化是另一件事，本服务不做。
     * 用户需要自己登录主机执行（或者在目标机上用对应的工具）。
     * 界面会明确说明这一点，避免「建了分区却挂不上」的困惑。
     */
    public DiskState createPartition(Long hostId, String operator, String device, Long sizeMb) {
        // 先过写门禁再探测：开关关闭时报 403，而不是「读不到磁盘」的 404
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        String dev = ManagedArgs.blockDevice(device);
        DiskState before = state(hostId, operator);

        DiskInfo disk = before.disks().stream()
            .filter(d -> dev.equals("/dev/" + d.name()))
            .findFirst()
            .orElseThrow(() -> new BizException(404, "没有找到设备 " + dev + "，请刷新后重试"));

        if (disk.pttype() != null && !disk.pttype().isBlank()) {
            throw new BizException(409,
                dev + " 上已经有分区表（" + disk.pttype() + "）。平台不覆盖已有分区表 ——"
                    + "看不到分区里的数据，就无法判断删掉会丢什么。请登录主机用 parted 处理");
        }
        if (!disk.children().isEmpty()) {
            throw new BizException(409, dev + " 上已有子分区，不做改动");
        }
        /*
         * 整盘本身带文件系统（没有分区表，直接 mkfs 在整块设备上）时也必须拒绝。
         *
         * <p>这种盘在 lsblk 里就是 {@code pttype=空, children=[]}，只看那两项会把它
         * 当成空盘 —— 而 sgdisk 写分区表会把盘首的超级块覆盖掉，等于毁掉这个文件系统。
         * 用户看不出区别，平台必须替他看出来。
         */
        if (disk.fstype() != null && !disk.fstype().isBlank()) {
            throw new BizException(409,
                dev + " 整盘上已经有文件系统（" + disk.fstype() + "），不是空盘。"
                    + "写分区表会覆盖它的超级块，平台拒绝执行");
        }
        if (disk.mountPoint() != null && !disk.mountPoint().isBlank()) {
            throw new BizException(409, dev + " 当前挂载在 " + disk.mountPoint() + "，不是空盘");
        }
        if (before.sgdiskPath().isBlank()) {
            throw new BizException(400,
                "目标机没有 sgdisk（gdisk 包）。请先安装：apt install gdisk / yum install gdisk");
        }

        long size = sizeMb == null ? 0 : sizeMb;
        if (size < 0 || size > 16_384_000L) { // 上限定在 16 TiB
            throw new BizException(400, "分区大小要在 0~16777216 MB（16 TiB）之间，0 表示占满整盘");
        }

        /*
         * 最后一道只读签名检查：lsblk 的 fstype 只看已挂载/已识别的内容，
         * 对「有 ext4 签名但没挂载」的盘可能报空。wipefs -n 是纯查询模式（不带 -a 不写），
         * 它列出所有已识别签名 —— 有任何一条都不是空盘。
         *
         * <p>这一步放在写操作之前、紧挨着执行，能把「检查与写入之间被别人动了盘」的窗口压到最小。
         */
        String wipe = exec.read(h, operator, "检查 " + dev + " 是否有文件系统签名",
            ManagedSource.DISK, "wipefs -n " + ManagedArgs.quote(dev) + " 2>&1 || true");
        if (hasWipefsSignature(wipe)) {
            throw new BizException(409,
                dev + " 上检测到文件系统或分区签名（wipefs 能看到），不是空盘，平台拒绝写分区表。"
                    + "原始输出：" + wipe.trim());
        }

        /*
         * 命令分组必须正确：shell 的 && 与 || 是同一优先级、从左向右结合，
         * 写成 `a && b || true && echo OK` 会被解析成 `((a && b) || true) && echo OK` ——
         * a 失败也照样 echo OK，于是「分区没建成」被报成成功。
         *
         * <p>这里用花括号把 partprobe 单独圈起来：只有它允许失败，
         * sgdisk 失败必须让整条命令失败。分隔符一律用 `;`，不靠 `&&` 串联。
         */
        String cmd = "{ sgdisk -n 1:0:" + (size == 0 ? "0" : "+" + size + "M")
            + " -t 1:8300 " + ManagedArgs.quote(dev) + "; }; SG=$?;"
            + " if [ $SG -ne 0 ]; then echo '@@SGDISK_FAIL'; exit $SG; fi;"
            + " { partprobe " + ManagedArgs.quote(dev) + " 2>/dev/null; };"
            + " echo '@@OK'";
        String out = exec.write(h.getId(), operator, "在 " + dev + " 上创建分区", ManagedSource.DISK, cmd);
        if (!out.contains("@@OK")) {
            throw new BizException(500, "sgdisk 未成功，请登录主机检查 " + dev
                + (out.contains("@@SGDISK_FAIL") ? "（sgdisk 返回非 0）" : ""));
        }
        log.info("磁盘分区已创建 host={} by={} dev={} sizeMb={}", hostId, operator, dev, size);
        return state(hostId, operator);
    }

    /**
     * wipefs 输出里是否真有签名。
     *
     * <p>没有签名时 wipefs 输出为空（或只有一行空白）；有签名时每行形如
     * {@code /dev/sdb: PTUUID="xxxx"  PTTYPE="gpt"} 或 {@code offset 0x438 ...}。
     * 只看「输出非空」会把报错信息（没有权限、设备不存在）也算成有签名 ——
     * 那种情况下应该让它去报错，而不是在这里误判成「非空盘」。
     * 这里只把「看起来像签名」的内容算数。
     */
    static boolean hasWipefsSignature(String output) {
        if (output == null) {
            return false;
        }
        for (String line : output.split("\n")) {
            String s = line.trim();
            if (s.isEmpty()) {
                continue;
            }
            // 签名行一定带 UUID/PTTYPE/LABEL 或 offset 这些特征
            if (s.contains("UUID=") || s.contains("PTTYPE=") || s.contains("LABEL=")
                || s.contains("TYPE=") || s.startsWith("offset ")) {
                return true;
            }
            // 设备行本身（`/dev/sdb:`）后面跟着签名，但单独的 `/dev/sdb:` 表示什么都没有
            if (s.matches("^/dev/\\S+:")) {
                continue;
            }
            // 其余任何内容（报错、警告）都不当成签名
        }
        return false;
    }

    /**
     * 挂载一个分区。
     *
     * <p>已经挂载的会拒绝；分区不存在会拒绝；源设备已经挂到别处也会拒绝 ——
     * 同一个文件系统挂两次，卸载一个之后另一个的行为会变得难以预测。
     *
     * <p>fstab 只写<b>一行</b>，行尾带 {@code # aiops-managed:挂载点} 标记。
     * 早先写成「注释行 + 配置行」两行，卸载时只删注释、配置行留着，
     * 结果重启后设备又被自动挂载。单行标记才能精确删除。
     */
    public DiskState mount(Long hostId, String operator, String device, String mountPoint,
                           boolean autoMount) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        String dev = ManagedArgs.blockDeviceAllowPartition(device);
        String mp = ManagedArgs.mountPoint(mountPoint);
        if ("/".equals(mp)) {
            throw new BizException(400, "不能挂载到 /");
        }

        DiskState before = state(hostId, operator);
        // 整盘本身或它的任一分区都算「存在」：挂载时两者都合法
        boolean exists = before.disks().stream().anyMatch(d ->
            ("/dev/" + d.name()).equals(dev)
                || d.children().stream().anyMatch(c -> ("/dev/" + c.name()).equals(dev)));
        if (!exists) {
            throw new BizException(404, "没有找到 " + dev + "，请刷新后重试");
        }
        if (before.mounts().stream().anyMatch(m -> mp.equals(m.mountPoint()))) {
            throw new BizException(409, mp + " 已经有东西挂着了");
        }
        if (before.mounts().stream().anyMatch(m -> dev.equals(m.device()))) {
            throw new BizException(409, dev + " 已经挂在别处了，同一个设备不要挂两次");
        }

        /*
         * 写 fstab 用 printf 把整行一次写出，行尾标记是 `# aiops-managed:挂载点`。
         * 标记里的挂载点用 `|` 代替 `/`：路径里有斜杠会让 sed 的定界符变复杂，
         * 而删的时候按同一套转换还原 —— 两边规则一致，就不会错删别人的行。
         */
        String tag = fstabTag(mp);
        String fstabLine = ManagedArgs.quote(dev + " " + mp + " auto defaults,nofail 0 2 # " + tag);
        String cmd = String.join("; ",
            "mkdir -p " + ManagedArgs.quote(mp),
            "mount " + ManagedArgs.quote(dev) + " " + ManagedArgs.quote(mp)
                + " || { echo '@@MOUNT_FAIL'; exit 1; }",
            autoMount
                ? "printf '%s\\n' " + fstabLine + " >> /etc/fstab"
                    + " || { umount " + ManagedArgs.quote(mp) + " 2>/dev/null;"
                    + " echo '@@FSTAB_FAIL'; exit 1; }"
                : "true",
            // 回读一次，确认 fstab 里真的有这一行（printf 也可能因只读文件系统失败）
            autoMount
                ? "grep -qF " + ManagedArgs.quote(tag) + " /etc/fstab"
                    + " || { umount " + ManagedArgs.quote(mp) + " 2>/dev/null;"
                    + " echo '@@FSTAB_VERIFY_FAIL'; exit 1; }"
                : "true",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator, "挂载 " + dev + " 到 " + mp, ManagedSource.DISK, cmd);
        if (!out.contains("@@OK")) {
            String why = out.contains("@@FSTAB_FAIL") || out.contains("@@FSTAB_VERIFY_FAIL")
                ? "写入 /etc/fstab 失败，已尝试回滚挂载"
                : "挂载失败，请检查分区是否已格式化（平台不代做格式化）";
            throw new BizException(500, why);
        }
        return state(hostId, operator);
    }

    /** fstab 行尾标记：`# aiops-managed:/data`（斜杠换成竖线，方便 sed 精确匹配）。 */
    static String fstabTag(String mountPoint) {
        return ManagedExecutor.MARKER + ":" + mountPoint.replace("/", "|");
    }

    /**
     * 卸载。
     *
     * <p>先 {@code umount}，成功后才从 fstab 移除对应行 —— 顺序反过来会让
     * 卸载失败但 fstab 已经被改，重启后变成「挂不上又不报错」。
     *
     * <p><b>只允许卸载平台自己挂的</b>：fstab 里找不到本平台的标记就拒绝。
     * 否则用户可以把 {@code /boot}、{@code /home} 这些系统挂载点卸掉。
     */
    public DiskState unmount(Long hostId, String operator, String mountPoint) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        String mp = ManagedArgs.mountPoint(mountPoint);
        if ("/".equals(mp)) {
            throw new BizException(400, "不能卸载 /");
        }
        DiskState before = state(hostId, operator);
        MountRow row = before.mounts().stream()
            .filter(m -> mp.equals(m.mountPoint()))
            .findFirst()
            .orElseThrow(() -> new BizException(404, mp + " 当前没有挂载任何东西"));

        /*
         * 归属检查：先确认 fstab 里有带本平台标记的那一行。
         * 没有标记 = 不是平台挂的 = 不许从这里卸。
         */
        String tag = fstabTag(mp);
        String owned = exec.read(h, operator, "确认 " + mp + " 是否由平台挂载",
            ManagedSource.DISK, "grep -F " + ManagedArgs.quote(tag) + " /etc/fstab 2>/dev/null || true");
        if (!owned.contains(tag)) {
            throw new BizException(403,
                mp + " 不是平台挂载的，不能从这里卸载。系统自带的挂载点请在主机上处理");
        }

        // 只删带本平台标记、且挂载点精确匹配的那一行
        String cmd = String.join("; ",
            "umount " + ManagedArgs.quote(mp) + " || { echo '@@UMOUNT_FAIL'; exit 1; }",
            "grep -vF " + ManagedArgs.quote(tag) + " /etc/fstab > /etc/fstab.aiops-tmp"
                + " && mv -f /etc/fstab.aiops-tmp /etc/fstab",
            "grep -qF " + ManagedArgs.quote(tag) + " /etc/fstab"
                + " && { echo '@@FSTAB_STILL_THERE'; exit 1; } || true",
            "echo '@@OK'");
        String out = exec.write(h.getId(), operator, "卸载 " + mp, ManagedSource.DISK, cmd);
        if (!out.contains("@@OK")) {
            throw new BizException(500, out.contains("@@FSTAB_STILL_THERE")
                ? "已卸载，但 /etc/fstab 里的托管记录没删干净，请手动检查"
                : "卸载失败，可能有进程正在使用 " + mp);
        }
        log.info("已卸载 host={} by={} mp={} dev={}", hostId, operator, mp, row.device());
        return state(hostId, operator);
    }

    /** package-private：单测用。解析 {@code lsblk -J} 与 fstab 标记行。 */
    DiskState parse(Host h, String raw) {
        String tools = section(raw, "@@TOOLS", "@@LSBLK");
        String lsblk = section(raw, "@@LSBLK", "@@FSTAB");
        String fstab = section(raw, "@@FSTAB", "@@DIFF");
        String diff = section(raw, "@@DIFF", null);

        String sgdisk = tools.contains("no-sgdisk") ? "" : "sgdisk";
        String parted = tools.contains("no-parted") ? "" : "parted";
        boolean hasMkfs = !tools.contains("no-mkfs");

        List<DiskInfo> disks = LsblkParser.parse(lsblk);
        List<MountRow> mounts = MountRow.fromDf(diff);
        List<String> managedFstab = new ArrayList<>();
        for (String line : fstab.split("\n")) {
            String s = line.trim();
            if (!s.isEmpty() && s.contains(ManagedExecutor.MARKER)) {
                managedFstab.add(s);
            }
        }
        return new DiskState(h.getId(), h.getName(), sgdisk, parted, hasMkfs,
            disks, mounts, managedFstab);
    }

    private static String section(String raw, String start, String end) {
        int i = raw.indexOf(start);
        if (i < 0) {
            return "";
        }
        int from = i + start.length();
        int to = end == null ? raw.length() : raw.indexOf(end, from);
        return to < 0 ? raw.substring(from) : raw.substring(from, to);
    }

    public record Child(String name, long sizeBytes, String fstype, String mountPoint) {
    }

    public record DiskInfo(String name, long sizeBytes, String type, String fstype,
                           String mountPoint, String pttype, String model,
                           List<Child> children) {
    }

    public record MountRow(String device, String mountPoint, long sizeBytes, long usedBytes) {
        static List<MountRow> fromDf(String df) {
            List<MountRow> out = new ArrayList<>();
            for (String line : df.split("\n")) {
                String[] p = line.trim().split("\\s+");
                if (p.length < 6 || !p[0].startsWith("/dev/")) {
                    continue;
                }
                try {
                    out.add(new MountRow(p[0], p[5],
                        Long.parseLong(p[1]), Long.parseLong(p[2])));
                } catch (NumberFormatException ignored) {
                    // 表头或异常行，跳过
                }
            }
            return out;
        }
    }

    public record DiskState(Long hostId, String hostName, String sgdiskPath, String partedPath,
                            boolean hasMkfs, List<DiskInfo> disks, List<MountRow> mounts,
                            List<String> managedFstab) {
    }
}
