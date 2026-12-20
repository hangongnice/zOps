package com.aiops.agent.tool;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamApproval;
import com.aiops.team.TeamApprovalService;
import com.aiops.team.TeamMember;
import com.aiops.team.TeamMemberRepository;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 查询当前账号在所属团队里可见的待审批高危操作单（严格只读）。 */
@Component
public class ListPendingApprovalsTool implements AgentTool {
    public static final String NAME = "list_pending_approvals";

    private final TeamMemberRepository memberRepo;
    private final TeamApprovalService approvalService;
    private final UserRepositories.UserRepo userRepo;

    public ListPendingApprovalsTool(TeamMemberRepository memberRepo,
                                    TeamApprovalService approvalService,
                                    UserRepositories.UserRepo userRepo) {
        this.memberRepo = memberRepo;
        this.approvalService = approvalService;
        this.userRepo = userRepo;
    }

    @Override public String name() { return NAME; }

    @Override
    public String description() {
        return """
            查询当前账号在团队中待处理的高危操作审批申请（含申请编号、主机、命令、风险等级、申请人与过期时间）。
            用户询问"有哪些待审批""团队审批中心有没有待办"时调用此工具。
            """;
    }

    @Override public Map<String, Object> parameters() { return Map.of(); }
    @Override public List<String> requiredParams() { return List.of(); }
    @Override public boolean readOnly() { return true; }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.operator().isBlank()) {
            return "无法识别当前操作者身份，无法查询审批单。";
        }
        SysUser user = userRepo.findByUsername(ctx.operator()).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return "当前账号不可用，无法查询审批单。";
        }

        List<TeamMember> memberships = memberRepo.findByUserId(user.getId());
        if (memberships.isEmpty()) {
            return "当前账号未加入任何团队，暂无团队审批单。";
        }

        List<TeamApproval> pending = new ArrayList<>();
        for (TeamMember m : memberships) {
            try {
                for (TeamApproval a : approvalService.list(m.getTeamId(), user)) {
                    if (!TeamApproval.STATUS_PENDING.equals(a.getStatus())) continue;
                    if (ctx.hostScope() != null && !ctx.hostScope().contains(a.getHostId())) continue;
                    pending.add(a);
                }
            } catch (BizException ignored) {
                // 已解散或无权查看的团队跳过
            }
        }

        if (pending.isEmpty()) {
            return "当前没有待处理的团队高危操作审批单。";
        }

        StringBuilder sb = new StringBuilder("当前有 ").append(pending.size()).append(" 条待审批高危操作：\n\n");
        for (TeamApproval a : pending.stream().limit(15).toList()) {
            sb.append("- 审批单 #T").append(a.getId())
              .append(" [风险 ").append(a.getRisk()).append("]")
              .append(" 主机：").append(a.getHostName()).append(" (hostId=").append(a.getHostId()).append(")\n");
            sb.append("  申请人：").append(a.getApplicantName())
              .append(" | 命令：").append(a.getCommand()).append('\n');
            sb.append("  理由：").append(a.getReason());
            if (a.getExpiresAt() != null) sb.append(" | 过期时间：").append(a.getExpiresAt());
            sb.append('\n');
        }
        sb.append("\n提示：团队管理员可在审批中心或通过消息网关指令 /yes T<编号>、/no T<编号> 处理（不能审批自己发起的申请）。");
        return sb.toString();
    }
}
