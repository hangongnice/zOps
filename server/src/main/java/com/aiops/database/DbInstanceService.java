package com.aiops.database;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.DbRepositories;
import com.aiops.security.SecurityService;
import jakarta.transaction.Transactional;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 数据库实例登记：增删改查与权限校验。
 *
 * <p>权限规则与主机保持一致——只看得到、只改得了自己登记的实例，管理员也不例外。
 * 口令与主机密码用同一套 AES-GCM 密钥加密，换密钥后旧记录解不开，
 * 接口会提示"重新填写"，而不是抛 500。
 */
@Service
public class DbInstanceService {

    /** 对外视图：绝不包含口令。 */
    public record View(Long id, String name, Long hostId, String hostName, String engine,
                       Integer port, String dbUser, String note, String createdAt) {
    }

    /**
     * 请求体。字段长度与 db_instance 列定义一致，端口在 1~65535；
     * 创建人由服务端从登录态写入，请求里即使带了同名字段也不会被采纳。
     */
    public record Request(
        @Size(max = 64, message = "名称最长 64 字符") String name,
        Long hostId,
        @Pattern(regexp = "(?i)mysql|postgres|redis|mongodb", message = "暂只支持 mysql、postgres、redis 与 mongodb") String engine,
        @Min(value = 1, message = "端口必须在 1~65535 之间")
        @Max(value = 65535, message = "端口必须在 1~65535 之间") Integer port,
        @Size(max = 64, message = "登录账号最长 64 字符") String dbUser,
        String password,
        @Size(max = 255, message = "备注最长 255 字符") String note) {
    }

    private final DbRepositories.DbInstanceRepo repo;
    private final HostService hostService;
    private final SecurityService crypto;

    public DbInstanceService(DbRepositories.DbInstanceRepo repo, HostService hostService,
                             SecurityService crypto) {
        this.repo = repo;
        this.hostService = hostService;
        this.crypto = crypto;
    }

    @Transactional
    public List<View> list(String operator) {
        List<DbInstance> rows = repo.findByCreatedByOrderByIdDesc(operator);
        Map<Long, String> hostNames = hostNames(rows);
        List<View> out = new ArrayList<>(rows.size());
        for (DbInstance d : rows) {
            out.add(toView(d, hostNames.get(d.getHostId())));
        }
        return out;
    }

    /** 一次取回列表里所有主机名，避免逐条查库。主机已删除时返回空字符串。 */
    private Map<Long, String> hostNames(List<DbInstance> rows) {
        List<Long> ids = rows.stream().map(DbInstance::getHostId).filter(java.util.Objects::nonNull)
            .distinct().toList();
        return hostService.namesByIds(ids);
    }

    @Transactional
    public View create(Request req, String operator) {
        validate(req, true);
        Host h = hostService.require(req.hostId());
        hostService.assertCanUse(h, operator);

        DbInstance d = new DbInstance();
        apply(d, req);
        d.setPasswordEnc(crypto.encrypt(req.password() == null ? "" : req.password()));
        d.setCreatedBy(operator);
        return toView(repo.save(d), h.getName());
    }

    @Transactional
    public View update(Long id, Request req, String operator) {
        DbInstance d = require(id, operator);
        validate(req, false);
        Host h = null;
        if (req.hostId() != null) {
            h = hostService.require(req.hostId());
            hostService.assertCanUse(h, operator);
        }
        apply(d, req);
        if (req.password() != null && !req.password().isBlank()) {
            d.setPasswordEnc(crypto.encrypt(req.password()));
        }
        DbInstance saved = repo.save(d);
        String hostName = h != null ? h.getName() : hostName(saved.getHostId());
        return toView(saved, hostName);
    }

    @Transactional
    public void delete(Long id, String operator) {
        repo.delete(require(id, operator));
    }

    /** 取一条并校验归属；不存在与不属于自己返回同样的错误，避免探测他人数据。 */
    @Transactional
    public DbInstance require(Long id, String operator) {
        DbInstance d = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "数据库实例不存在"));
        if (!d.getCreatedBy().equals(operator)) {
            throw new BizException(403, "只能操作自己登记的数据库实例");
        }
        return d;
    }

    /** 解密口令；解不开返回 null，由调用方给出可读提示。 */
    public String decryptPassword(DbInstance d) {
        try {
            return crypto.decrypt(d.getPasswordEnc());
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static final String CREDENTIAL_BROKEN_HINT =
        "无法解密这个实例保存的口令：加密密钥可能已更换，请「编辑」它重新填写口令。";

    private void validate(Request req, boolean creating) {
        String name = req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) {
            throw new BizException(400, "名称不能为空");
        }
        if (name.length() > 64) {
            throw new BizException(400, "名称最长 64 字符");
        }
        if (creating && !DbInstance.ENGINE_REDIS.equals(req.engine())
            && (req.password() == null || req.password().isBlank())) {
            throw new BizException(400, "新增实例时口令不能为空");
        }
        if (creating && req.hostId() == null) {
            throw new BizException(400, "请选择数据库所在的主机");
        }
        String engine = req.engine() == null ? DbInstance.ENGINE_MYSQL : req.engine().strip();
        // Redis / MongoDB 只支持登记与连接测试：它们的「库」语义和 SQL 系不同，
        // 不能套用同一套建库/备份/账号流程。
        if (!DbInstance.ENGINE_MYSQL.equals(engine) && !DbInstance.ENGINE_POSTGRES.equals(engine)
            && !DbInstance.ENGINE_REDIS.equals(engine) && !DbInstance.ENGINE_MONGODB.equals(engine)) {
            throw new BizException(400, "暂只支持 mysql、postgres、redis 与 mongodb");
        }
        String dbUser = req.dbUser() == null ? "" : req.dbUser().strip();
        if (dbUser.isEmpty() && !DbInstance.ENGINE_REDIS.equals(engine)) {
            throw new BizException(400, "登录账号不能为空");
        }
        if (dbUser.length() > 64) {
            throw new BizException(400, "登录账号最长 64 字符");
        }
        if (req.note() != null && req.note().strip().length() > 255) {
            throw new BizException(400, "备注最长 255 字符");
        }
        if (req.port() == null || req.port() < 1 || req.port() > 65535) {
            throw new BizException(400, "端口必须在 1~65535 之间");
        }
    }

    private void apply(DbInstance d, Request req) {
        if (req.name() != null && !req.name().isBlank()) {
            d.setName(req.name().strip());
        }
        if (req.hostId() != null) {
            d.setHostId(req.hostId());
        }
        if (req.engine() != null && !req.engine().isBlank()) {
            d.setEngine(req.engine().strip());
        }
        if (req.port() != null) {
            d.setPort(req.port());
        }
        if (req.dbUser() != null && (!req.dbUser().isBlank()
            || DbInstance.ENGINE_REDIS.equals(d.getEngine()))) {
            d.setDbUser(req.dbUser().strip());
        }
        if (req.note() != null) {
            d.setNote(req.note().strip());
        }
    }

    private View toView(DbInstance d, String hostName) {
        return new View(d.getId(), d.getName(), d.getHostId(), hostName == null ? "" : hostName,
            d.getEngine(), d.getPort(), d.getDbUser(), d.getNote(),
            d.getCreatedAt() == null ? null : d.getCreatedAt().toString());
    }

    /** 单条场景（创建/更新）取一次主机名；列表走 {@link #hostNames} 批量读取。 */
    private String hostName(Long hostId) {
        try {
            return hostService.require(hostId).getName();
        } catch (RuntimeException ignored) {
            // 主机被删了也不影响查看登记信息
            return "";
        }
    }
}
