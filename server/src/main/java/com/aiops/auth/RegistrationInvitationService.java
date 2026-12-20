package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;

@Service
public class RegistrationInvitationService {
    private final RegistrationInvitationRepository repo;
    private final UserRepositories.UserRepo users;
    private final IdentityPolicy identity;
    private final SecureRandom random = new SecureRandom();
    public RegistrationInvitationService(RegistrationInvitationRepository repo, UserRepositories.UserRepo users, IdentityPolicy identity) {
        this.repo = repo; this.users = users; this.identity = identity;
    }
    public record View(Long id, String maskedCode, String status, Instant createdAt, String usedBy, Instant usedAt) { }
    public record Issued(String code, View invitation) { }
    private void requireAdmin(SysUser operator) {
        if (!identity.isPlatformAdmin(operator)) throw new BizException(403, "只有团队版平台管理员可以发放注册邀请码");
    }
    public List<View> list(SysUser operator) {
        requireAdmin(operator);
        return repo.findTop100ByOrderByIdDesc().stream().map(this::view).toList();
    }
    @Transactional
    public Issued issue(SysUser operator) {
        requireAdmin(operator);
        byte[] bytes = new byte[18]; random.nextBytes(bytes);
        String code = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var invitation = new RegistrationInvitation();
        invitation.codeHash = hash(code); invitation.codeSuffix = code.substring(code.length() - 4);
        invitation.createdBy = operator.getId();
        return new Issued(code, view(repo.saveAndFlush(invitation)));
    }
    @Transactional
    public void revoke(Long id, SysUser operator) {
        requireAdmin(operator);
        var invitation = repo.lockById(id).orElseThrow(() -> new BizException(404, "邀请码不存在"));
        if (invitation.usedBy != null) throw new BizException(409, "邀请码已使用，不能撤销注册");
        if (invitation.revokedAt == null) { invitation.revokedAt = Instant.now(); repo.save(invitation); }
    }
    public void validate(String code) { active(repo.findByCodeHash(hash(code)).orElse(null)); }
    /** 与创建账号处于同一事务，避免失败耗码及并发重复使用。 */
    @Transactional
    public void consume(String code, Long userId) {
        var invitation = active(repo.lockByCodeHash(hash(code)).orElse(null));
        invitation.usedBy = userId; invitation.usedAt = Instant.now(); repo.save(invitation);
    }
    private RegistrationInvitation active(RegistrationInvitation invitation) {
        if (invitation == null || invitation.usedBy != null || invitation.revokedAt != null)
            throw new BizException(400, "邀请码无效、已使用或已撤销");
        return invitation;
    }
    private String hash(String code) {
        if (code == null || code.isBlank()) throw new BizException(400, "请填写管理员发放的邀请码");
        String normalized = code.trim();
        if (!normalized.matches("[A-Za-z0-9_-]{24}")) throw new BizException(400, "邀请码格式不正确");
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private View view(RegistrationInvitation invitation) {
        String status = invitation.usedBy != null ? "USED" : invitation.revokedAt != null ? "REVOKED" : "ACTIVE";
        String username = invitation.usedBy == null ? null
            : users.findById(invitation.usedBy).map(SysUser::getUsername).orElse("已删除账号");
        return new View(invitation.id, "••••" + invitation.codeSuffix, status, invitation.createdAt, username, invitation.usedAt);
    }
}
