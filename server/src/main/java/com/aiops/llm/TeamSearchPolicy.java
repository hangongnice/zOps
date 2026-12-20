package com.aiops.llm;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.HostRepositories;
import com.aiops.team.Team;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRepository;
import com.aiops.team.TeamRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 团队只管理检索许可。个人偏好和检索密钥仍属于各自账号。 */
@Service
public class TeamSearchPolicy {
    private static final Logger log = LoggerFactory.getLogger(TeamSearchPolicy.class);
    public enum PlatformMode { TEAMS, ENABLED, DISABLED }
    public enum TeamMode { INHERIT, ENABLED, DISABLED }
    public record Permission(String name, TeamMode mode, boolean allowed, boolean canManage) {}

    private final SystemConfigService config;
    private final TeamRepository teams;
    private final TeamMemberRepository members;
    private final HostRepositories.HostRepo hosts;

    public TeamSearchPolicy(SystemConfigService config, TeamRepository teams,
                            TeamMemberRepository members, HostRepositories.HostRepo hosts) {
        this.config = config;
        this.teams = teams;
        this.members = members;
        this.hosts = hosts;
    }

    private static String key(long id) { return "llm.team." + id + ".web_search"; }

    // 兼容已有显式开关。未设置时没有团队默认获权，组长可在本组明确开放。
    public PlatformMode platformMode() {
        String value = config.get(LlmConfigService.KEY_WEB_SEARCH);
        if (value == null || value.isBlank()) return PlatformMode.TEAMS;
        return "true".equalsIgnoreCase(value) ? PlatformMode.ENABLED : PlatformMode.DISABLED;
    }

    private TeamMode mode(long id) {
        String value = config.get(key(id));
        if (value == null || value.isBlank()) return TeamMode.INHERIT;
        return "true".equalsIgnoreCase(value) ? TeamMode.ENABLED : TeamMode.DISABLED;
    }

    static boolean permits(PlatformMode platform, TeamMode team) {
        if (platform == PlatformMode.DISABLED || team == TeamMode.DISABLED) return false;
        return team == TeamMode.ENABLED || platform == PlatformMode.ENABLED;
    }

    public Map<Long, Permission> forUser(long userId, boolean platformAdmin) {
        if (config.personalMode()) return Map.of();
        var memberships = members.findActiveForUser(userId);
        if (memberships.isEmpty()) return Map.of();
        Map<Long, TeamRole> roles = new LinkedHashMap<>();
        for (var member : memberships) roles.put(member.getTeamId(), member.getRole());
        Map<Long, Permission> result = new LinkedHashMap<>();
        var platform = platformMode();
        for (Team team : teams.findAllById(roles.keySet())) {
            if (team.getDissolvedAt() != null) continue;
            long id = team.getId();
            var rule = mode(id);
            result.put(id, new Permission(team.getName(), rule, permits(platform, rule),
                    platformAdmin || roles.get(id) == TeamRole.ADMIN));
        }
        return result;
    }

    @Transactional
    public void update(long teamId, TeamMode next, long userId, boolean platformAdmin) {
        if (config.personalMode()) throw new BizException(403, "个人版没有团队检索策略");
        if (teamId <= 0 || next == null) throw new BizException(400, "请选择团队和检索策略");
        teams.lockById(teamId).filter(t -> t.getDissolvedAt() == null)
                .orElseThrow(() -> new BizException(404, "团队不存在或已解散"));
        if (!platformAdmin && members.findByTeamIdAndUserId(teamId, userId)
                .filter(m -> m.getRole() == TeamRole.ADMIN).isEmpty()) {
            throw new BizException(403, "仅本组组长或平台管理员可更改联网检索权限");
        }
        if (next == TeamMode.ENABLED && platformMode() == PlatformMode.DISABLED) {
            throw new BizException(403, "平台已统一关闭联网检索，请联系平台管理员");
        }
        config.set(key(teamId), next == TeamMode.INHERIT ? "" : Boolean.toString(next == TeamMode.ENABLED));
        log.info("团队检索策略变更 team={} user={} mode={}", teamId, userId, next);
    }

    /** 不接受客户端提供的团队作为授权依据。组内所有目标必须同时允许，跨组检索不借用其中一组的许可。 */
    public boolean allowsTargets(long userId, Long hostId, Set<Long> scope) {
        if (config.personalMode()) return true;
        var platform = platformMode();
        if (platform == PlatformMode.DISABLED) return false;
        Set<Long> targets = scope != null ? scope : hostId == null ? Set.of() : Set.of(hostId);
        if (targets.isEmpty()) {
            // 未限定主机时不能凭某一个组的授权检索。
            return scope == null && platform == PlatformMode.ENABLED && members.findActiveForUser(userId)
                    .stream().allMatch(m -> permits(platform, mode(m.getTeamId())));
        }
        if (hostId != null && !targets.contains(hostId)) return false;
        var owners = hosts.searchOwners(targets);
        if (owners.size() != targets.size()) return false;
        var permissions = forUser(userId, false);
        for (var owner : owners) {
            Long team = owner.getTeamId();
            if (team == null) {
                if (platform != PlatformMode.ENABLED) return false;
            } else if (!permissions.containsKey(team) || !permissions.get(team).allowed()) return false;
        }
        return true;
    }
}
