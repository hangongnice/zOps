package com.aiops.team;

import com.aiops.agent.AgentSession;
import com.aiops.agent.SessionEventService;
import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.notice.NoticeService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;

/** 团队诊断交接：只读取持久化报告和工具事件，不接受浏览器提交的证据正文。 */
@Service
public class TeamHandoffService {
    private static final String EXEC = "exec_command";
    @org.springframework.beans.factory.annotation.Autowired private TeamHandoffChangeRepository changes;
    private final TeamHandoffRepository repo;
    private final TeamService teams;
    private final HostService hosts;
    private final HostRepositories.HostRepo hostRepo;
    private final SessionRepositories.SessionRepo sessions;
    private final SessionEventService events;
    private final UserRepositories.UserRepo users;
    private final NoticeService notices;
    private final SystemConfigService config;
    private final ObjectMapper mapper;

    public TeamHandoffService(TeamHandoffRepository repo, TeamService teams, HostService hosts,
                              HostRepositories.HostRepo hostRepo, SessionRepositories.SessionRepo sessions,
                              SessionEventService events, UserRepositories.UserRepo users, NoticeService notices,
                              SystemConfigService config, ObjectMapper mapper) {
        this.repo = repo; this.teams = teams; this.hosts = hosts; this.hostRepo = hostRepo;
        this.sessions = sessions; this.events = events; this.users = users; this.notices = notices;
        this.config = config; this.mapper = mapper;
    }

    public record Evidence(String callId, String command, String stdout, String stderr) {}
    public record Recipient(Long id, String username, String nickname) {}
    public record Options(Long teamId, Long hostId, String hostName, String rootCause,
                          List<Evidence> evidence, List<Recipient> recipients) {}
    private record Source(Host host, ObjectNode report, List<Evidence> evidence) {}

    @Transactional(readOnly = true)
    public Options options(Long sessionId, Long reportId, SysUser user) {
        Source source = source(sessionId, reportId, user, false);
        List<Recipient> recipients = new ArrayList<>();
        for (TeamMember member : teams.getTeamMembers(source.host().getTeamId())) {
            if (!member.getRole().canOperate() || member.getUserId().equals(user.getId())) continue;
            users.findById(member.getUserId()).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
                .ifPresent(u -> recipients.add(new Recipient(u.getId(), u.getUsername(), u.getNickname())));
        }
        return new Options(source.host().getTeamId(), source.host().getId(), source.host().getName(),
            safe(source.report().path("rootCause").asText(""), 4000), source.evidence(), recipients);
    }

    @Transactional
    public Map<String, Object> create(Long sessionId, Long reportId, Long recipientId,
                                      List<String> callIds, String nextStep, SysUser user) {
        if (recipientId == null || recipientId.equals(user.getId())) throw new BizException(400, "请选择另一名团队运维或组长");
        if (callIds == null || callIds.isEmpty() || callIds.size() > 10 || new HashSet<>(callIds).size() != callIds.size()) {
            throw new BizException(400, "请选择一至十条不重复的可核验证据");
        }
        String step = safe(nextStep, 1000);
        if (step.isBlank()) throw new BizException(400, "请填写下一步");
        Source source = source(sessionId, reportId, user, true);
        if (!teams.canOperate(source.host().getTeamId(), recipientId)) {
            throw new BizException(403, "接手人必须是当前团队的运维或组长");
        }
        SysUser recipient = users.findById(recipientId).filter(u -> Integer.valueOf(1).equals(u.getStatus()))
            .orElseThrow(() -> new BizException(400, "接手账号不存在或已停用"));
        Map<String, Evidence> allowed = new LinkedHashMap<>();
        source.evidence().forEach(e -> allowed.put(e.callId(), e));
        List<Evidence> selected = new ArrayList<>();
        for (String callId : callIds) {
            Evidence e = allowed.get(callId);
            if (e == null) throw new BizException(400, "证据不存在、未完成或不属于该主机：" + safe(callId, 80));
            selected.add(e);
        }
        String rootCause = safe(source.report().path("rootCause").asText(""), 4000);
        if (rootCause.isBlank()) throw new BizException(400, "该报告没有可交接的根因推断");
        TeamHandoff item = new TeamHandoff();
        item.setTeamId(source.host().getTeamId()); item.setHostId(source.host().getId());
        item.setHostName(source.host().getName()); item.setSenderId(user.getId()); item.setSenderName(user.getUsername());
        item.setRecipientId(recipient.getId()); item.setRecipientName(recipient.getUsername());
        item.setSessionId(sessionId); item.setReportId(reportId); item.setRootCause(rootCause);
        item.setEvidenceJson(mapper.writeValueAsString(selected)); item.setNextStep(step);
        item = repo.saveAndFlush(item);
        // 通知只有记录标识，详情必须重新鉴权。
        notices.pushTeamText(recipient.getId(), item.getTeamId(), "团队诊断交接", String.valueOf(item.getId()), "TEAM_HANDOFF", "ASSIGNED", "HANDOFF", item.getId(), user.getId());
        return view(item, true);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(Long teamId, SysUser user) {
        requireTeamMode();
        if (!teams.isTeamMember(teamId, user.getId())) throw new BizException(403, "你不是该团队的成员");
        List<Map<String, Object>> result = new ArrayList<>();
        for (TeamHandoff item : repo.findTop100ByTeamIdOrderByCreatedAtDesc(teamId)) {
            try { requireAccess(item, user, false); result.add(view(item, false)); }
            catch (BizException ignored) { /* 主机移组或权限变化后不再列出。 */ }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(Long id, SysUser user) {
        TeamHandoff item = require(id);
        requireAccess(item, user, false);
        return view(item, true);
    }

    @Transactional
    public Map<String, Object> accept(Long id, SysUser user) {
        TeamHandoff item = require(id);
        requireAccess(item, user, true);
        requireRecipient(item, user);
        if ("CLOSED".equals(item.getStatus())) throw new BizException(409, "交接已关闭");
        if ("PENDING".equals(item.getStatus()) && repo.accept(id, user.getId(), Instant.now()) != 1)
            throw new BizException(409, "交接责任人或状态已变更，请刷新");
        return view(require(id), true);
    }

    @Transactional
    public Map<String, Object> review(Long id, SysUser user) {
        TeamHandoff item = require(id);
        requireAccess(item, user, true);
        requireRecipient(item, user);
        if ("PENDING".equals(item.getStatus())) throw new BizException(409, "请先接手再标记复核");
        if ("CLOSED".equals(item.getStatus())) throw new BizException(409, "交接已关闭");
        if ("ACCEPTED".equals(item.getStatus()) && repo.review(id, user.getId(), Instant.now()) != 1)
            throw new BizException(409, "交接责任人或状态已变更，请刷新");
        return view(require(id), true);
    }

    private Source source(Long sessionId, Long reportId, SysUser user, boolean lock) {
        requireTeamMode();
        if (sessionId == null || reportId == null) throw new BizException(400, "缺少会话或报告标识");
        AgentSession session = sessions.findById(sessionId)
            .filter(s -> user.getUsername().equals(s.getCreatedBy()))
            .orElseThrow(() -> new BizException(404, "会话不存在或不属于当前账号"));
        if (session.getHostId() == null || session.getGroupId() != null || !"DIAGNOSE".equals(session.getTaskMode())) {
            throw new BizException(400, "仅支持绑定单台主机的诊断会话");
        }
        ObjectNode report = events.report(sessionId, reportId);
        if (!report.path("hostId").isIntegralNumber() || report.path("hostId").asLong() != session.getHostId()) {
            throw new BizException(400, "报告目标与会话主机不一致");
        }
        Host host;
        if (lock) {
            Long teamId = hostRepo.findTeamIdById(session.getHostId())
                .orElseThrow(() -> new BizException(400, "该主机不是团队共享主机"));
            teams.lockActiveTeam(teamId);
            host = hostRepo.lockById(session.getHostId()).orElseThrow(() -> new BizException(404, "主机不存在"));
            if (!teamId.equals(host.getTeamId())) throw new BizException(409, "主机归属已变化，请重新选择");
        } else {
            host = hosts.require(session.getHostId());
        }
        if (host.getTeamId() == null) throw new BizException(400, "该主机不是团队共享主机");
        hosts.assertCanUse(host, user.getUsername());
        return new Source(host, report, evidence(sessionId, reportId, host.getId()));
    }

    private List<Evidence> evidence(Long sessionId, Long reportId, Long hostId) {
        Map<String, List<JsonNode>> calls = new LinkedHashMap<>();
        Map<String, List<JsonNode>> results = new LinkedHashMap<>();
        for (Map<String, Object> event : events.list(sessionId)) {
            if (((Number) event.get("id")).longValue() >= reportId) break;
            String type = String.valueOf(event.get("type"));
            JsonNode data = mapper.valueToTree(event.get("data"));
            String callId = data.path("callId").asText("");
            String name = data.path("toolName").asText("");
            if ("ToolCall".equals(type)) {
                if ("exec_on_multiple_hosts".equals(name)) throw new BizException(400, "会话包含多主机命令，不能安全交接");
                if (data.path("hostId").isIntegralNumber() && data.path("hostId").asLong() != hostId) {
                    throw new BizException(400, "会话包含其他主机的工具记录，不能安全交接");
                }
                if (EXEC.equals(name) && (!data.path("hostId").isIntegralNumber() || data.path("hostId").asLong() != hostId)) {
                    throw new BizException(400, "工具记录缺少可核验的目标主机");
                }
                if (EXEC.equals(name) && !data.path("pending").asBoolean(false) && !callId.isBlank()) {
                    calls.computeIfAbsent(callId, k -> new ArrayList<>()).add(data);
                }
            } else if ("ToolResult".equals(type) && EXEC.equals(name) && !callId.isBlank()) {
                results.computeIfAbsent(callId, k -> new ArrayList<>()).add(data);
            }
        }
        List<Evidence> out = new ArrayList<>();
        for (var entry : calls.entrySet()) {
            List<JsonNode> matches = results.getOrDefault(entry.getKey(), List.of());
            if (entry.getValue().size() != 1 || matches.size() != 1) continue;
            JsonNode call = entry.getValue().getFirst();
            JsonNode result = matches.getFirst();
            if (!call.path("readOnly").asBoolean(false) || !result.path("ok").asBoolean(false)
                    || !result.path("exitCode").isIntegralNumber() || result.path("exitCode").asInt() != 0) continue;
            String stdout = safe(result.path("stdout").asText(""), 4000);
            String stderr = safe(result.path("stderr").asText(""), 2000);
            if (stdout.isBlank() && stderr.isBlank()) continue;
            out.add(new Evidence(entry.getKey(), safe(call.path("command").asText(""), 1000), stdout, stderr));
        }
        return out;
    }

    private void requireAccess(TeamHandoff item, SysUser user, boolean lock) {
        requireTeamMode();
        if (lock) teams.lockActiveTeam(item.getTeamId());
        Host host = lock ? hostRepo.lockById(item.getHostId()).orElse(null) : hosts.find(item.getHostId()).orElse(null);
        if (host == null || !Objects.equals(host.getTeamId(), item.getTeamId())
                || !teams.isTeamMember(item.getTeamId(), user.getId())) {
            throw new BizException(403, "团队成员资格或主机归属已变化，无法访问交接记录");
        }
        hosts.assertCanView(host, user.getUsername());
    }

    private void requireRecipient(TeamHandoff item, SysUser user) {
        if (!item.getRecipientId().equals(user.getId()) || !teams.canOperate(item.getTeamId(), user.getId())) {
            throw new BizException(403, "只有当前接手人可以处理交接");
        }
    }

    private TeamHandoff require(Long id) {
        return repo.findById(id).orElseThrow(() -> new BizException(404, "交接记录不存在"));
    }
    private void requireTeamMode() {
        if (config.personalMode()) throw new BizException(403, "个人版不能访问团队交接");
    }
    private static String safe(String text, int limit) {
        String value = AuditQueryService.sanitize(text == null ? "" : text).trim();
        return value.length() <= limit ? value : value.substring(0, limit) + "\n…（已截断）";
    }
    private Map<String, Object> view(TeamHandoff item, boolean detail) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", item.getId()); out.put("teamId", item.getTeamId()); out.put("hostId", item.getHostId());
        out.put("hostName", item.getHostName()); out.put("senderId", item.getSenderId()); out.put("senderName", item.getSenderName());
        out.put("recipientId", item.getRecipientId()); out.put("recipientName", item.getRecipientName());
        out.put("status", item.getStatus()); out.put("createdAt", item.getCreatedAt());
        out.put("acceptedAt", item.getAcceptedAt()); out.put("reviewedAt", item.getReviewedAt());
        if (detail) {
            out.put("rootCause", item.getRootCause()); out.put("evidence", mapper.readTree(item.getEvidenceJson()));
            out.put("nextStep", item.getNextStep());
            out.put("responsibilityChanges", changes.findByHandoffIdOrderByIdAsc(item.getId()));
        }
        return out;
    }
}
