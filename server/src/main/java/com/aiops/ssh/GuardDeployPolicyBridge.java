package com.aiops.ssh;

import com.aiops.ssh.CommandGuard.GuardDecision;
import java.util.List;

/** Narrow cross-package access to the existing package-private deployment policy. */
public final class GuardDeployPolicyBridge {
    private GuardDeployPolicyBridge() {}

    public static GuardDecision decide(String command) {
        return DeployPolicy.decide(command);
    }
    public static GuardDecision decidePersonalFullAuto(String command) {
        return DeployPolicy.decidePersonalFullAuto(command);
    }
    public static String policyPath(String raw) { return DeployPolicy.policyPath(raw); }
    public static boolean isCredentialFile(String path) {
        return DeployPolicy.isCredentialFile(path);
    }
    public static GuardDecision checkCredentialRedirect(List<String> argv) {
        return DeployPolicy.checkCredentialRedirect(argv);
    }
    public static GuardDecision judgeAccountAndAuth(String exe, List<String> argv, String all, String normalized) {
        return DeployPolicy.judgeAccountAndAuth(exe, argv, all, normalized);
    }
}
