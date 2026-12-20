package com.aiops.vm;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 虚拟机模板：把某台虚拟机的 domain XML 存下来，供日后参照。
 *
 * <p>模板只是一份配置文本，不执行、不还原磁盘。真正重建仍然走「新建虚拟机」。
 */
@Service
public class VmTemplateService {

    private static final int SSH_TIMEOUT_SECONDS = 25;
    private static final int MAX_XML = 1024 * 1024;

    private final VmTemplateRepo repo;
    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;

    public VmTemplateService(VmTemplateRepo repo, HostService hostService, SshExecutor ssh,
                             SshReadGate gate, AuditQueryService audit) {
        this.repo = repo;
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
    }

    public List<VmTemplate> list() {
        return repo.findAllByOrderByCreatedAtDesc();
    }

    /** 从现有虚拟机导出 XML 存成模板。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public VmTemplate saveFromVm(Long hostId, String vmName, String name, String description,
                                 String operator) {
        if (!VmParsers.isValidName(vmName)) {
            throw new BizException(400, "虚拟机名称不合法");
        }
        if (name == null || name.trim().isEmpty()) {
            throw new BizException(400, "模板名称不能为空");
        }
        if (name.trim().length() > 100) {
            throw new BizException(400, "模板名称过长（上限 100 字）");
        }
        repo.findByName(name.trim()).ifPresent(x -> {
            throw new BizException(400, "已有同名模板：" + name.trim());
        });

        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, "virsh dumpxml " + vmName + " 2>&1",
            "导出虚拟机模板", operator);
        String xml = r.stdout() == null ? "" : r.stdout();
        if (!xml.contains("<domain")) {
            throw new BizException(502, "没有读到虚拟机的 XML 定义");
        }
        if (xml.length() > MAX_XML) {
            throw new BizException(400, "虚拟机 XML 过大，未保存");
        }

        VmTemplate t = new VmTemplate();
        t.setName(name.trim());
        t.setDescription(description == null ? null : description.trim());
        t.setXml(xml);
        t.setCreatedBy(operator);
        hostService.assertCanUse(hostService.require(hostId), operator);
        return repo.save(t);
    }

    /** 共享资源：本人或管理员才能删。 */
    @Transactional
    public void delete(Long id, String operator, boolean admin) {
        VmTemplate t = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "模板不存在"));
        com.aiops.managed.Ownership.assertCanModify("模板", t.getCreatedBy(), operator, admin);
        repo.deleteById(id);
    }

    private SshExecutor.SshExecResult exec(Host h, String command, String kind, String operator) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r = ssh.exec(h, password, command, SSH_TIMEOUT_SECONDS);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            boolean ok = r != null && r.isSuccess();
            String reason = ok ? null : (r == null ? "连接主机失败"
                : (r.errorMessage() == null || r.errorMessage().isBlank()
                    ? "退出码 " + r.exitCode() : r.errorMessage()));
            try {
                audit.recordForHost(h, operator, kind, CommandAudit.SOURCE_VM,
                    ok, reason, r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变操作结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }
}
