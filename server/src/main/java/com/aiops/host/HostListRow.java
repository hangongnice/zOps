package com.aiops.host;

import java.time.Instant;
import java.time.LocalDate;

/** 主机列表投影。仅校验已有 SSH 验证记录时需要密文，投影本身不保留密文。 */
public record HostListRow(Long id, String name, String host, Integer port, String username,
                          String osDesc, String hostKeyType, String hostKeyFp, String note, String createdBy,
                          Instant createdAt, Instant updatedAt, String env, String room, String tags, String owner,
                          Integer specCpu, Integer specMemMb, Integer specDiskGb, LocalDate expireAt,
                          String status, Instant lastCheckAt, String lastCheckError, Long teamId,
                          String authType, boolean hasPrivateKey, boolean hasPassphrase, Instant sshVerifiedAt) {
    public HostListRow(Long id, String name, String host, Integer port, String username, String osDesc,
                       String hostKeyType, String hostKeyFp, String note, String createdBy,
                       Instant createdAt, Instant updatedAt, String env, String room, String tags, String owner,
                       Integer specCpu, Integer specMemMb, Integer specDiskGb, LocalDate expireAt,
                       String status, Instant lastCheckAt, String lastCheckError, Long teamId,
                       String authType, boolean hasPrivateKey, boolean hasPassphrase,
                       Instant verifiedAt, String verifiedConfig, String passwordEnc, String keyEnc, String phraseEnc) {
        this(id, name, host, port, username, osDesc, hostKeyType, hostKeyFp, note, createdBy, createdAt, updatedAt,
            env, room, tags, owner, specCpu, specMemMb, specDiskGb, expireAt, status, lastCheckAt, lastCheckError,
            teamId, authType, hasPrivateKey, hasPassphrase,
            verifiedAt != null && verifiedConfig != null && verifiedConfig.equals(HostService.connectionConfig(
                host, port, username, authType, passwordEnc, keyEnc, phraseEnc, hostKeyFp)) ? verifiedAt : null);
    }

    HostService.HostView toView(Boolean canManage, Boolean canWriteManaged) {
        return new HostService.HostView(id, name, host, port, username, osDesc, hostKeyType, hostKeyFp,
            note, createdBy, timestamp(createdAt), timestamp(updatedAt), env, room, tags, owner,
            specCpu, specMemMb, specDiskGb, expireAt, status, timestamp(lastCheckAt), lastCheckError,
            teamId, canManage, authType, hasPrivateKey, hasPassphrase, timestamp(sshVerifiedAt), canWriteManaged);
    }

    private static String timestamp(Instant value) {
        return value == null ? null : value.toString();
    }
}
