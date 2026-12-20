package com.aiops.ssh.guard;

import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.List;
import java.util.Locale;

/** ProcessCommand checks. */
final class ProcessCommandRules {
    private ProcessCommandRules() {}

    // kill/pkill/killall 按【信号】分档：
    //   -l/-0 只读；-CONT 与 Term 类（默认 TERM、-HUP…）是恢复/优雅退出，按普通写；
    //   只有 -9/-KILL 强杀不给收尾机会、可能丢数据，才算危险。
    // pkill / killall 走同一套，否则换成按名字匹配就把这道闸绕过去了。
    static GuardDecision checkKill(String exe, List<String> argv) {
        boolean onlyCheck = false;
        boolean sawTarget = false;
        boolean sawSignal = false;

        for (int i = 1; i < argv.size(); i++) {
            String a = argv.get(i);

            if (a.equals("-l") || a.equals("-L") || a.equals("-0")) {
                onlyCheck = true;
                continue;
            }
            if (a.equals("-CONT") || a.equals("-sCONT") || a.equals("-sCONTINUE")) {
                sawSignal = true;
                continue;
            }
            if (a.equals("-s")) {
                if (i + 1 >= argv.size()) {
                    return killDangerous(exe, "(缺少信号参数)");
                }
                String sig = argv.get(++i);
                if ("0".equals(sig)) {
                    onlyCheck = true;
                    continue;
                }
                if (isHardKill(sig)) {
                    return killDangerous(exe, sig);
                }
                sawSignal = true;
                continue;
            }
            if (a.startsWith("--signal=")) {
                String sig = a.substring("--signal=".length());
                if ("0".equals(sig)) {
                    onlyCheck = true;
                    continue;
                }
                if (isHardKill(sig)) {
                    return killDangerous(exe, sig);
                }
                sawSignal = true;
                continue;
            }
            if (a.startsWith("-s") && a.length() > 2) {
                String sig = a.substring(2);
                if ("0".equals(sig)) {
                    onlyCheck = true;
                    continue;
                }
                if (isHardKill(sig)) {
                    return killDangerous(exe, sig);
                }
                sawSignal = true;
                continue;
            }
            if (a.length() > 1 && a.charAt(0) == '-') {
                if (isHardKill(a.replaceFirst("^-+", ""))) {
                    return killDangerous(exe, a);
                }
                sawSignal = true;
                continue;
            }
            sawTarget = true;
        }

        if (onlyCheck && !sawSignal) {
            return GuardDecision.allow();
        }
        if (!sawTarget && "kill".equals(exe)) {
            return GuardDecision.normalWrite("kill 缺少进程号");
        }
        return GuardDecision.normalWrite(
            exe + " 发送的是终止类信号（进程可优雅退出、服务能重启回来），按普通写操作处理");
    }

    static boolean isHardKill(String sig) {
        String s = sig.toUpperCase(Locale.ROOT);
        return s.equals("9") || s.equals("KILL") || s.equals("SIGKILL");
    }

    static GuardDecision killDangerous(String exe, String sig) {
        return GuardDecision.dangerous(
            exe + " 发送的是 " + sig + "（强杀）：进程没有收尾机会，可能丢数据，属于不可逆操作");
    }
}
