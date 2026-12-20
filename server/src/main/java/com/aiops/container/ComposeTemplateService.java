package com.aiops.container;

import com.aiops.common.BizException;
import com.aiops.common.LibraryAccess;
import static com.aiops.common.LibraryAccess.nameScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 编排模板：存取 compose 片段，不执行。 */
@Service
public class ComposeTemplateService {

    private static final int MAX_NAME = 100;
    private static final int MAX_DESC = 255;
    private static final int MAX_CONTENT = 256 * 1024;

    private final ComposeTemplateRepo repo;

    private final LibraryAccess access;

    public ComposeTemplateService(ComposeTemplateRepo repo, LibraryAccess access) {
        this.access = access;
        this.repo = repo;
    }

    public List<ComposeTemplate> list(LibraryAccess.Viewer viewer) {
        return repo.visible(viewer.userId(), viewer.roles().keySet());
    }

    public ComposeTemplate require(Long id, LibraryAccess.Viewer viewer) {
        var item = repo.findById(id).orElseThrow(() -> new BizException(404, "模板不存在"));
        viewer.requireRead(item.getOwnerId(), item.getTeamId(), false);
        return item;
    }

    @Transactional
    public ComposeTemplate create(String name, String description, String content, String operator, Long teamId) {
        var viewer = access.forWrite(operator, null, teamId);
        viewer.requirePublish(viewer.userId(), null, teamId);
        validate(name, description, content);
        repo.findByNameScopeAndName(nameScope(viewer.userId(), teamId), name.trim()).ifPresent(x -> {
            throw new BizException(400, "已有同名模板：" + name.trim());
        });
        ComposeTemplate t = new ComposeTemplate();
        t.setName(name.trim());
        t.setDescription(description == null ? null : description.trim());
        t.setContent(content);
        t.setCreatedBy(operator);
        t.setOwnerId(viewer.userId());
        t.setTeamId(teamId);
        return repo.save(t);
    }

    /** 共享资源：本人或管理员才能改（模板里可能含私有仓库凭据，不该被人覆盖）。 */
    @Transactional
    public ComposeTemplate update(Long id, String name, String description, String content,
                                  String operator, Long requestedTeam, boolean changeScope) {
        validate(name, description, content);
        ComposeTemplate t = repo.lockById(id)
            .orElseThrow(() -> new BizException(404, "模板不存在"));
        Long teamId = changeScope ? requestedTeam : t.getTeamId();
        var viewer = access.forWrite(operator, t.getTeamId(), teamId);
        viewer.requireEdit(t.getOwnerId(), t.getTeamId());
        viewer.requirePublish(t.getOwnerId(), t.getTeamId(), teamId);
        t.setTeamId(teamId);
        repo.findByNameScopeAndName(nameScope(t.getOwnerId(), teamId), name.trim()).ifPresent(x -> {
            if (!x.getId().equals(id)) {
                throw new BizException(400, "已有同名模板：" + name.trim());
            }
        });
        t.setName(name.trim());
        t.setDescription(description == null ? null : description.trim());
        t.setContent(content);
        return repo.save(t);
    }

    @Transactional
    public void delete(Long id, String operator) {
        ComposeTemplate t = repo.lockById(id)
            .orElseThrow(() -> new BizException(404, "模板不存在"));
        access.forWrite(operator, t.getTeamId(), null).requireEdit(t.getOwnerId(), t.getTeamId());
        repo.deleteById(id);
    }

    private static void validate(String name, String description, String content) {
        if (name == null || name.trim().isEmpty()) {
            throw new BizException(400, "模板名称不能为空");
        }
        if (name.trim().length() > MAX_NAME) {
            throw new BizException(400, "模板名称过长（上限 " + MAX_NAME + " 字）");
        }
        if (description != null && description.length() > MAX_DESC) {
            throw new BizException(400, "说明过长（上限 " + MAX_DESC + " 字）");
        }
        if (content == null || content.trim().isEmpty()) {
            throw new BizException(400, "模板内容不能为空");
        }
        if (content.length() > MAX_CONTENT) {
            throw new BizException(400, "模板内容过长（上限 256KB）");
        }
    }
}
