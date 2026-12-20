package com.aiops.security;

import com.aiops.common.BizException;
import com.aiops.repo.SessionRepositories;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class TokenRevocationService {
    private final SessionRepositories.RevokedTokenRepo repo;
    private final SecurityService jwt;

    public TokenRevocationService(SessionRepositories.RevokedTokenRepo repo, SecurityService jwt) {
        this.repo = repo;
        this.jwt = jwt;
    }

    public boolean isRevoked(String token) {
        return isRevokedFingerprint(fingerprint(token));
    }

    public boolean isRevokedFingerprint(String fingerprint) {
        try {
            return repo.existsById(fingerprint);
        } catch (RuntimeException e) {
            throw new BizException(503, "登录状态校验暂不可用，请稍后重试");
        }
    }

    public String revoke(String token) {
        SecurityService.VerifiedToken verified = jwt.verifyFull(token);
        if (verified == null) return null;
        String fingerprint = fingerprint(token);
        try {
            repo.insertIfAbsent(fingerprint, Instant.ofEpochSecond(verified.expiresAt()));
        } catch (RuntimeException e) {
            throw new BizException(503, "退出登录失败，请稍后重试");
        }
        return fingerprint;
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 3_600_000)
    public void deleteExpired() {
        repo.deleteExpired(Instant.now());
    }

    static String fingerprint(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
