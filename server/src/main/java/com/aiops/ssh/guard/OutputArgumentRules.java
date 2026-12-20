package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.List;
import static com.aiops.ssh.guard.GuardRuleCatalog.DENIED_ARGS;
import static com.aiops.ssh.guard.GuardRuleCatalog.GLUED_WRITE_O_EXES;
import static com.aiops.ssh.guard.GuardRuleCatalog.WRITE_O_EXES;
import static com.aiops.ssh.guard.GuardRuleCatalog.WRITE_TO_FILE_ARGS;

/** OutputArgument checks. */
public final class OutputArgumentRules {
    private OutputArgumentRules() {}

    /**
     * 写盘参数必须逐个参数独立检查。
     *
     * <p>不能与子命令共用同一个循环，否则 `curl http://a.com -o /tmp/x` 会漏网；
     * `--opt=value` 要同时比对 "=" 前的选项名；粘连短选项（sort -o/etc/passwd）也要看。
     */
    static GuardDecision checkWriteArgs(String exe, List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            String optionName = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
            if (DENIED_ARGS.contains(arg) || DENIED_ARGS.contains(optionName)
                || isWriteToFileArg(exe, arg) || isWriteToFileArg(exe, optionName)
                || gluedWriteToFileArg(exe, arg)) {
                return GuardDecision.hardBlock(
                    "'" + exe + "' 的参数 '" + arg + "' 会写文件，只读命令不允许");
            }
        }
        return null;
    }

    /** uniq 的第二个文件名是输出文件 —— 写盘，不是只读。 */
    static GuardDecision checkUniq(List<String> argv) {
        int positional = 0;
        boolean endOfOptions = false;
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if (!endOfOptions && "--".equals(a)) {
                endOfOptions = true;
                continue;
            }
            if (!endOfOptions && a.startsWith("-")) {
                continue;
            }
            positional++;
        }
        if (positional >= 2) {
            return GuardDecision.normalWrite(
                "uniq 的第二个文件名是输出文件，会写入磁盘，不属于只读操作");
        }
        return GuardDecision.allow();
    }

    /** xxd -r 会把十六进制内容还原并写到输出文件 —— 写盘，不是只读。 */
    static GuardDecision checkXxd(List<String> argv) {
        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);
            if ("--revert".equals(a) || (a.startsWith("-r") && !a.startsWith("--"))) {
                return GuardDecision.normalWrite(
                    "xxd -r 会把内容还原并写入文件，不属于只读操作");
            }
        }
        return GuardDecision.allow();
    }

    /** 取粘连短选项的选项名：-d@file → -d，-XDELETE → -X；不是粘连写法返回 null。 */
    static String gluedShortOption(String arg) {
        if (arg == null || arg.length() <= 2 || !arg.startsWith("-") || arg.startsWith("--")) {
            return null;
        }
        return arg.substring(0, 2);
    }

    /**
     * 只读白名单命令里「把活交给外部程序」的参数。
     *
     * <p>sort 本身只是排序，语法上改不了系统状态；但 GNU sort 的
     * {@code --compress-program=PROG} 会把临时文件的压缩工作交给 PROG 执行 ——
     * 等价于「以 sort 的名义执行任意命令」。
     *
     * <p>这条路径比看上去危险得多：sort 在白名单里被判为只读，只读结论会让
     * AI 自审与人工审批全部跳过，审计还会记成 {@code allowed=true}，
     * 一次执行即取得目标机上的任意代码执行能力。
     *
     * <p>与 {@code DeployPolicy} 共用这一份判定：部署模式只看 DeployPolicy 的结论，
     * 两边各写一份必然漂移 —— 这正是 {@code sed -n '1e'} 那条漏洞的成因。
     *
     * @return 危险档决定；没有这类参数时返回 null（调用方按原有语义继续处理）
     */
    public static GuardDecision checkProgramExecutorArgs(String exe, List<String> argv) {
        if (!"sort".equals(exe)) {
            return null;
        }
        for (int i = 1; i < argv.size(); i++) {
            String arg = argv.get(i);
            String optionName = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
            if ("--compress-program".equals(optionName)) {
                return GuardDecision.dangerous(
                    "sort 的 --compress-program 会调用指定的外部程序执行压缩，"
                        + "等价于执行任意命令，需要确认：" + String.join(" ", argv));
            }
        }
        return null;
    }

    /**
     * 某个参数是不是「把输出写到文件」。
     *
     * <p>带命令名一起判，是因为 {@code -o} 在不同命令上语义相反：
     * {@code sort -o out.txt} 是写文件，{@code kubectl get pods -o wide} 是选输出格式。
     */
    static boolean isWriteToFileArg(String exe, String arg) {
        if (!WRITE_TO_FILE_ARGS.contains(arg)) {
            return false;
        }
        boolean formatOnly = "-o".equals(arg) || "--output".equals(arg);
        if (!formatOnly) {
            return true;
        }
        // -o / --output 在绝大多数白名单命令上是「输出格式」而不是写文件：
        // grep -o 只输出匹配段、journalctl -o json、lsblk/findmnt -o NAME、ps -o pid。
        // 以前一律按写盘硬拒，最常用的几条只读命令全被误拦；现在只对
        // 真正用 -o 写文件的命令（sort/sar/curl）判写。
        return WRITE_O_EXES.contains(exe);
    }

    /**
     * 粘连短选项的写盘形式：{@code sort -o/etc/passwd}、{@code sort -or.txt}。
     * 整词精确匹配看不到这类写法，等于把写盘参数当无害放行（带空格的
     * {@code sort -o /etc/passwd} 是拦的，两条路必须同档）。
     *
     * <p>curl 的粘连 -o 由 {@link CurlExfilDetector#checkCurl} 单独审 —— 下载落盘是合法运维动作，
     * 语义是「要人确认」而不是硬拒，通用检查抢先会把这档语义改掉。
     */
    static boolean gluedWriteToFileArg(String exe, String arg) {
        if (arg.length() <= 2 || !arg.startsWith("-o") || arg.startsWith("--")) {
            return false;
        }
        return GLUED_WRITE_O_EXES.contains(exe);
    }
}
