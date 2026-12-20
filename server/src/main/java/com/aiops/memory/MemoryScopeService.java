package com.aiops.memory;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamService;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** 个人记忆与团队共享记忆的归属、管理权及诊断引用范围。 */
@Service
public class MemoryScopeService {
    public record Scope(Long userId, Long teamId) {
        public boolean shared() { return teamId != null; }
    }
    public record Access(boolean shared, Long teamId, boolean canManage) {}

    private final SystemConfigService config;
    private final TeamService teams;
    private final UserRepositories.UserRepo users;
    private final HostRepositories.HostRepo hosts;
    private final HostRepositories.HostGroupRepo groups;
    private final SessionRepositories.SessionRepo sessions;

    public MemoryScopeService(SystemConfigService config, TeamService teams,
                              UserRepositories.UserRepo users, HostRepositories.HostRepo hosts,
                              HostRepositories.HostGroupRepo groups, SessionRepositories.SessionRepo sessions) {
        this.config = config; this.teams = teams; this.users = users;
        this.hosts = hosts; this.groups = groups; this.sessions = sessions;
    }

    public Access access(SysUser user, Long teamId) {
        boolean shared = !config.personalMode();
        return new Access(shared, shared ? teamId : null,
            !shared || teamId != null && teams.isTeamAdmin(teamId, user.getId()));
    }

    public Scope requireManagement(SysUser user, Long teamId) {
        Access access = access(user, teamId);
        if (!access.canManage()) {
            if (teamId == null) throw new BizException(400, "请先选择运维组");
            throw new BizException(403, "只有本运维组的组长可以查看和管理共享记忆库");
        }
        return new Scope(user.getId(), access.teamId());
    }

    public boolean personal() { return config.personalMode(); }

    /** 以实际诊断主机决定团队，不能把默认团队的记忆带到另一组主机上。 */
    public Optional<Scope> forAgent(String username, Long hostId, Set<Long> hostScope, Long sessionId) {
        SysUser user = users.findByUsername(username).filter(u -> Integer.valueOf(1).equals(u.getStatus())).orElse(null);
        if (user == null) return Optional.empty();
        if (config.personalMode()) return Optional.of(new Scope(user.getId(), null));
        Set<Long> targetIds = new HashSet<>();
        if (hostScope != null) targetIds.addAll(hostScope);
        if (hostId != null) targetIds.add(hostId);
        if (sessionId != null) {
            var session = sessions.findById(sessionId).orElse(null);
            if (session == null || !Objects.equals(session.getCreatedBy(), username)) return Optional.empty();
            if (session.getGroupId() != null) {
                var group = groups.findById(session.getGroupId()).orElse(null);
                if (group == null || !Objects.equals(group.getCreatedBy(), username) || group.getHostIds().isEmpty()) {
                    return Optional.empty();
                }
                targetIds.addAll(group.getHostIds());
            } else if (targetIds.isEmpty() && session.getHostId() != null) targetIds.add(session.getHostId());
        }
        Long teamId = null;
        for (Long targetId : targetIds) {
            var host = hosts.findById(targetId).orElse(null);
            if (host == null || host.getTeamId() == null) return Optional.empty();
            if (teamId != null && !teamId.equals(host.getTeamId())) return Optional.empty();
            teamId = host.getTeamId();
        }
        if (targetIds.isEmpty()) {
            teamId = user.getDefaultTeamId();
            if (teamId == null) {
                var joined = teams.getUserTeams(user.getId());
                if (joined.size() == 1) teamId = joined.getFirst().getId();
            }
        }
        if (teamId == null || !teams.isTeamMember(teamId, user.getId())) return Optional.empty();
        return Optional.of(new Scope(user.getId(), teamId));
    }
}
