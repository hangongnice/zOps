package com.aiops.agent.tool;

import com.aiops.common.BizException;
import com.aiops.host.HostService;
import com.aiops.release.ReleaseService;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 查询当前空间的项目发布概览、环境版本、近期发布记录与待复核单（严格只读）。 */
@Component
public class ListReleasesTool implements AgentTool {
    public static final String NAME = "list_releases";

    private final ReleaseService releases;
    private final HostService hostService;
    private final UserRepositories.UserRepo userRepo;

    public ListReleasesTool(ReleaseService releases, HostService hostService, UserRepositories.UserRepo userRepo) {
        this.releases = releases;
        this.hostService = hostService;
        this.userRepo = userRepo;
    }

    @Override public String name() { return NAME; }

    @Override
    public String description() {
        return """
            查询项目发布模块里的项目列表、发布环境、最近发布执行记录（成功/失败/验收阶段）与待复核申请。
            用户询问"最近发布成功了吗""有哪些项目发布记录""线上跑的是哪个版本"时调用此工具。
            """;
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "hostId", Map.of("type", "integer", "description", "可选：主机 ID，用于定位对应的个人或团队发布空间；不填则用默认主机")
        );
    }

    @Override public List<String> requiredParams() { return List.of(); }
    @Override public boolean readOnly() { return true; }

    @Override
    public String guardKey(Map<String, Object> args) {
        return NAME + "::" + ToolContext.str(args, "hostId");
    }

    @Override
    public String execute(Map<String, Object> args, ToolContext ctx) {
        if (ctx == null || ctx.operator() == null || ctx.operator().isBlank()) {
            return "无法识别当前操作者身份，无法查询项目发布记录。";
        }
        SysUser user = userRepo.findByUsername(ctx.operator()).orElse(null);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            return "当前账号不可用，无法查询项目发布记录。";
        }
        Long hostId = ctx.resolveHostId(args);
        if (hostId == null) {
            List<Long> visible = hostService.listVisibleIds(user.getUsername());
            if (ctx.hostScope() != null) {
                visible = visible.stream().filter(ctx.hostScope()::contains).toList();
            }
            if (visible.isEmpty()) return "当前没有可查看的主机，无法定位发布空间。";
            hostId = visible.getFirst();
        } else if (!ctx.isHostAllowed(hostId)) {
            return "主机 " + hostId + " 不在当前排查允许的范围内。";
        }

        ReleaseService.Overview ov;
        try {
            ov = releases.overview(hostId, user);
        } catch (BizException e) {
            return "无法读取发布概览：" + e.getMessage();
        }

        if (ov.projects().isEmpty() && ov.runs().isEmpty()) {
            return "当前空间下暂无项目发布记录。";
        }

        Map<String, ReleaseService.Project> projectById = ov.projects().stream()
            .collect(Collectors.toMap(ReleaseService.Project::id, Function.identity(), (a, b) -> a));
        Map<String, ReleaseService.Target> targetById = ov.targets().stream()
            .collect(Collectors.toMap(ReleaseService.Target::id, Function.identity(), (a, b) -> a));
        Map<String, ReleaseService.Artifact> pkgById = ov.packages().stream()
            .collect(Collectors.toMap(ReleaseService.Artifact::id, Function.identity(), (a, b) -> a));
        Map<String, ReleaseService.Review> reviewByRun = ov.reviews().stream()
            .collect(Collectors.toMap(ReleaseService.Review::runId, Function.identity(), (a, b) -> a));

        StringBuilder sb = new StringBuilder();
        sb.append("项目发布概览（").append(ov.projects().size()).append(" 个项目，")
          .append(ov.targets().size()).append(" 个环境，")
          .append(ov.runs().size()).append(" 条记录）：\n\n");

        for (var p : ov.projects().stream().limit(10).toList()) {
            sb.append("• 项目：").append(p.name()).append("（类型 ").append(p.kind()).append("）\n");
            ov.targets().stream().filter(t -> p.id().equals(t.projectId())).forEach(t -> {
                var good = t.lastGood() == null ? null : pkgById.get(t.lastGood());
                sb.append("  - 环境 ").append(t.name()).append(" (hostId=").append(t.hostId())
                  .append(", port=").append(t.port()).append(")，当前稳定版本：")
                  .append(good == null ? "无" : good.version()).append('\n');
            });
        }

        if (!ov.runs().isEmpty()) {
            sb.append("\n最近发布记录（最多 10 条）：\n");
            for (var r : ov.runs().stream().limit(10).toList()) {
                var t = targetById.get(r.targetId());
                var p = t == null ? null : projectById.get(t.projectId());
                var pkg = pkgById.get(r.packageId());
                var rev = reviewByRun.get(r.id());
                sb.append("- [").append(r.status()).append("] ")
                  .append(p == null ? "未知项目" : p.name()).append(" / ")
                  .append(t == null ? r.targetId() : t.name())
                  .append(" · 版本 ").append(pkg == null ? r.packageId() : pkg.version())
                  .append(r.recovery() ? "（回滚恢复）" : "")
                  .append(" · 发起人 ").append(r.actor())
                  .append(" · 阶段 ").append(r.stage() == null ? "-" : r.stage());
                if (r.endedMs() != null) sb.append(" · 结束 ").append(Instant.ofEpochMilli(r.endedMs()));
                if (rev != null && rev.reviewer() == null) sb.append(" [待团队复核]");
                if (r.detail() != null && !r.detail().isBlank()) sb.append("\n  说明：").append(r.detail());
                sb.append('\n');
            }
        }
        return sb.toString();
    }
}
