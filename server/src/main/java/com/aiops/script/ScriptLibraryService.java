package com.aiops.script;

import com.aiops.common.BizException;
import com.aiops.common.LibraryAccess;
import static com.aiops.common.LibraryAccess.nameScope;
import com.aiops.config.SystemConfigService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 脚本库：计划任务里可复用的脚本片段。
 *
 * <p>脚本库本身不执行，执行走 {@link ScriptRunService}（同一套只读护栏与审计）。
 *
 * <p>内置脚本是共享模板，管理账号可以删除或恢复默认版本。
 */
@Service
public class ScriptLibraryService {

    private static final int MAX_NAME = 100;
    private static final int MAX_DESC = 255;
    private static final int MAX_GROUP = 64;
    private static final int MAX_SCRIPT = 64 * 1024;

    private static final String BUILTINS_INITIALIZED = "scripts.builtins_initialized";

    private final ScriptLibraryRepo repo;
    private final SystemConfigService config;

    private final LibraryAccess access;

    public ScriptLibraryService(ScriptLibraryRepo repo, SystemConfigService config, LibraryAccess access) {
        this.access = access;
        this.repo = repo;
        this.config = config;
    }

    public List<ScriptLibrary> list(LibraryAccess.Viewer viewer) {
        return repo.visible(viewer.userId(), viewer.roles().keySet());
    }

    public List<ScriptLibrary> list(String operator) { return list(access.viewer(operator)); }

    public ScriptLibrary require(Long id, String operator) {
        ScriptLibrary s = repo.findById(id).orElseThrow(() -> new BizException(404, "脚本不存在"));
        access.viewer(operator).requireRead(s.getOwnerId(), s.getTeamId(), s.isSystem());
        return s;
    }

    private ScriptLibrary locked(Long id) {
        return repo.lockById(id).orElseThrow(() -> new BizException(404, "脚本不存在"));
    }

    @Transactional
    public ScriptLibrary create(String name, String description, String script, String groupName,
                                String operator, Long teamId) {
        var viewer = access.forWrite(operator, null, teamId);
        viewer.requirePublish(viewer.userId(), null, teamId);
        validate(name, description, script, groupName);
        repo.findByNameScopeAndName(nameScope(viewer.userId(), teamId), name.trim()).ifPresent(x -> {
            throw new BizException(400, "已有同名脚本：" + name.trim());
        });
        ScriptLibrary item = new ScriptLibrary();
        item.setName(name.trim());
        item.setDescription(trimToNull(description));
        item.setGroupName(trimToNull(groupName));
        item.setScript(script);
        item.setCreatedBy(operator);
        item.setOwnerId(viewer.userId());
        item.setTeamId(teamId);
        item.setIsSystem(0);
        return repo.save(item);
    }

    @Transactional
    public ScriptLibrary update(Long id, String name, String description, String script,
                                String groupName, String operator, Long requestedTeam, boolean changeScope) {
        validate(name, description, script, groupName);
        ScriptLibrary item = locked(id);
        if (item.isSystem()) throw new BizException(403, "内置脚本不可修改");
        Long teamId = changeScope ? requestedTeam : item.getTeamId();
        var viewer = access.forWrite(operator, item.getTeamId(), teamId);
        viewer.requireEdit(item.getOwnerId(), item.getTeamId());
        viewer.requirePublish(item.getOwnerId(), item.getTeamId(), teamId);
        item.setTeamId(teamId);
        repo.findByNameScopeAndName(nameScope(item.getOwnerId(), teamId), name.trim()).ifPresent(x -> {
            if (!x.getId().equals(id)) {
                throw new BizException(400, "已有同名脚本：" + name.trim());
            }
        });
        item.setName(name.trim());
        item.setDescription(trimToNull(description));
        item.setGroupName(trimToNull(groupName));
        item.setScript(script);
        return repo.save(item);
    }

    @Transactional
    public void delete(Long id, String operator) {
        ScriptLibrary item = locked(id);
        if (item.isSystem()) throw new BizException(403, "内置脚本需要共享管理权限");
        access.forWrite(operator, item.getTeamId(), null).requireEdit(item.getOwnerId(), item.getTeamId());
        repo.deleteById(id);
    }

    @Transactional
    public void deleteBuiltin(Long id) {
        ScriptLibrary item = locked(id);
        if (!item.isSystem()) {
            throw new BizException(409, "请选择系统内置脚本");
        }
        markBuiltinsInitialized();
        repo.deleteById(id);
    }

    /** 复制一份给自己：内置脚本也能克隆，克隆出来的副本可自由修改。 */
    @Transactional
    public ScriptLibrary clone(Long id, String operator) {
        ScriptLibrary src = locked(id);
        var viewer = access.forWrite(operator, src.getTeamId(), null);
        viewer.requireRead(src.getOwnerId(), src.getTeamId(), src.isSystem());
        String base = src.getName() + " 副本";
        String name = base;
        int n = 2;
        while (repo.findByNameScopeAndName(nameScope(viewer.userId(), null), name).isPresent()) {
            name = base + " " + n;
            n++;
        }
        ScriptLibrary copy = new ScriptLibrary();
        copy.setName(name);
        copy.setDescription(src.getDescription());
        copy.setGroupName(src.getGroupName());
        copy.setScript(src.getScript());
        copy.setCreatedBy(operator);
        copy.setOwnerId(viewer.userId());
        copy.setIsSystem(0);
        return repo.save(copy);
    }

    /** 导入结果：成功入库的条数，以及因同名被跳过的名字。 */
    public record ImportResult(int imported, List<String> skipped) {
    }

    /**
     * 批量导入为个人脚本。仅本人私有范围内的同名条目跳过 ——
     * 导入别人的脚本包时，最不该发生的就是悄悄改掉本机正在用的脚本。
     */
    @Transactional
    public ImportResult importAll(List<ScriptLibrary> incoming, String operator) {
        var viewer = access.viewer(operator);
        int imported = 0;
        List<String> skipped = new ArrayList<>();
        for (ScriptLibrary in : incoming) {
            if (in == null) {
                continue;
            }
            String name = in.getName() == null ? "" : in.getName().trim();
            if (name.isEmpty()) {
                continue;
            }
            if (repo.findByNameScopeAndName(nameScope(viewer.userId(), null), name).isPresent()) {
                skipped.add(name);
                continue;
            }
            try {
                validate(name, in.getDescription(), in.getScript(), in.getGroupName());
            } catch (BizException e) {
                skipped.add(name + "（" + e.getMessage() + "）");
                continue;
            }
            ScriptLibrary item = new ScriptLibrary();
            item.setName(name);
            item.setDescription(trimToNull(in.getDescription()));
            item.setGroupName(trimToNull(in.getGroupName()));
            item.setScript(in.getScript());
            item.setCreatedBy(operator);
            item.setOwnerId(viewer.userId());
            item.setIsSystem(0);
            repo.save(item);
            imported++;
        }
        return new ImportResult(imported, skipped);
    }

    @Transactional
    public int initializeBuiltins() {
        return builtinsInitialized() ? 0 : restoreBuiltins();
    }

    /** 按名称补齐缺失的模板，保留同名脚本。 */
    @Transactional
    public int restoreBuiltins() {
        int added = 0;
        for (BuiltinScripts.Entry e : BuiltinScripts.ENTRIES) {
            if (repo.findByNameScopeAndName("builtin", e.name()).isPresent()) {
                continue;
            }
            ScriptLibrary item = new ScriptLibrary();
            item.setName(e.name());
            item.setDescription(e.description());
            item.setGroupName(BuiltinScripts.GROUP);
            item.setScript(e.command());
            item.setCreatedBy(BuiltinScripts.GROUP);
            item.setIsSystem(1);
            repo.save(item);
            added++;
        }
        markBuiltinsInitialized();
        return added;
    }

    private boolean builtinsInitialized() {
        return "true".equals(config.get(BUILTINS_INITIALIZED));
    }

    private void markBuiltinsInitialized() {
        if (!builtinsInitialized()) {
            config.set(BUILTINS_INITIALIZED, "true");
        }
    }

    private static String trimToNull(String v) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private static void validate(String name, String description, String script, String group) {
        if (name == null || name.trim().isEmpty()) {
            throw new BizException(400, "脚本名称不能为空");
        }
        if (name.trim().length() > MAX_NAME) {
            throw new BizException(400, "脚本名称过长（上限 " + MAX_NAME + " 字）");
        }
        if (description != null && description.length() > MAX_DESC) {
            throw new BizException(400, "说明过长（上限 " + MAX_DESC + " 字）");
        }
        if (group != null && group.trim().length() > MAX_GROUP) {
            throw new BizException(400, "分组名过长（上限 " + MAX_GROUP + " 字）");
        }
        if (script == null || script.trim().isEmpty()) {
            throw new BizException(400, "脚本内容不能为空");
        }
        if (script.length() > MAX_SCRIPT) {
            throw new BizException(400, "脚本内容过长（上限 64KB）");
        }
    }
}
