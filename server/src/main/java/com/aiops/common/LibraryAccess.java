package com.aiops.common;

import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamMemberRepository;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

@Service
public class LibraryAccess {
    private final SystemConfigService config;
    private final UserRepositories.UserRepo users;
    private final TeamMemberRepository members;
    private final TeamService teams;

    public LibraryAccess(SystemConfigService config, UserRepositories.UserRepo users, TeamMemberRepository members, TeamService teams) {
        this.config = config; this.users = users; this.members = members; this.teams = teams;
    }

    public record Viewer(Long userId, Map<Long, TeamRole> roles) {
        public boolean canRead(Long ownerId, Long teamId, boolean builtin) {
            return builtin || (teamId == null ? userId.equals(ownerId) : roles.containsKey(teamId));
        }
        public boolean canEdit(Long ownerId, Long teamId) {
            if (teamId == null) return userId.equals(ownerId);
            TeamRole role = roles.get(teamId);
            return role == TeamRole.ADMIN || (role == TeamRole.OPERATOR && userId.equals(ownerId));
        }
        public void requireRead(Long ownerId, Long teamId, boolean builtin) {
            if (!canRead(ownerId, teamId, builtin)) throw new BizException(404, "资源不存在或不可见");
        }
        public void requireEdit(Long ownerId, Long teamId) {
            requireRead(ownerId, teamId, false);
            if (!canEdit(ownerId, teamId)) throw new BizException(403, "没有修改此资源的权限");
        }
        public void requirePublish(Long ownerId, Long current, Long target) {
            if (Objects.equals(current, target)) return;
            if (!userId.equals(ownerId)) throw new BizException(403, "只有创建人可以更改共享范围");
            if (target != null && (roles.get(target) == null || !roles.get(target).canOperate()))
                throw new BizException(403, "只能共享给自己有运维权限的团队");
        }
    }

    public Viewer viewer(String operator) {
        var user = users.findByUsername(operator).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(() -> new BizException(401, "账号不可用"));
        Map<Long, TeamRole> roles = new HashMap<>();
        if (!config.personalMode()) for (var member : members.findActiveForUser(user.getId()))
            roles.put(member.getTeamId(), member.getRole());
        return new Viewer(user.getId(), roles);
    }

    public Viewer forWrite(String operator, Long current, Long target) {
        Stream.of(current, target).filter(Objects::nonNull).distinct().sorted().forEach(teams::lockActiveTeam);
        return viewer(operator);
    }

    public static Long target(String visibility, Long teamId) {
        if (visibility == null && teamId == null || "PRIVATE".equals(visibility) && teamId == null) return null;
        if ((visibility == null || "TEAM".equals(visibility)) && teamId != null && teamId > 0) return teamId;
        throw new BizException(400, "请选择有效的共享范围和团队");
    }

    public static String nameScope(Long ownerId, Long teamId) {
        return teamId == null ? "u:" + ownerId : "t:" + teamId;
    }
}
