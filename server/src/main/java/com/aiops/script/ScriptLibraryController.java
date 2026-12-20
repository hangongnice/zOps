package com.aiops.script;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.common.LibraryAccess;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import com.aiops.user.SharedSettingsPolicy;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/** 脚本库：计划任务可复用的脚本片段；执行见 {@link ScriptRunController}。 */
@RestController
@RequestMapping("/api/scripts")
public class ScriptLibraryController {
    private final ScriptLibraryService service;
    private final UserRepositories.UserRepo userRepo;
    private final SharedSettingsPolicy sharedSettings;
    private final LibraryAccess access;

    public ScriptLibraryController(ScriptLibraryService service,
                                   UserRepositories.UserRepo userRepo,
                                   SharedSettingsPolicy sharedSettings, LibraryAccess access) {
        this.access = access;
        this.service = service;
        this.userRepo = userRepo;
        this.sharedSettings = sharedSettings;
    }

    public record ScriptView(Long id, String name, String description, String groupName,
                             boolean isSystem, String script, String createdBy,
                             String createdAt, String updatedAt, Long teamId, boolean canEdit, boolean canShare) {
    }

    @GetMapping
    public ApiResponse<List<ScriptView>> list(HttpServletRequest req) {
        var viewer = access.viewer(operator(req).getUsername());
        return ApiResponse.ok(service.list(viewer).stream().map(s -> toView(s, viewer)).toList());
    }

    @GetMapping("/{id}")
    public ApiResponse<ScriptView> get(@PathVariable Long id, HttpServletRequest req) {
        String operator = operator(req).getUsername();
        return ApiResponse.ok(toView(service.require(id, operator), access.viewer(operator)));
    }

    public record SaveRequest(String name, String description, String groupName, String script, String visibility, Long teamId) {
        public SaveRequest(String name, String description, String groupName, String script) {
            this(name, description, groupName, script, null, null);
        }
    }

    @PostMapping
    public ApiResponse<ScriptView> create(@RequestBody SaveRequest body, HttpServletRequest req) {
        SysUser u = operator(req);
        return ApiResponse.ok(toView(service.create(
            body == null ? null : body.name(),
            body == null ? null : body.description(),
            body == null ? null : body.script(),
            body == null ? null : body.groupName(),
            u.getUsername(), body == null ? null : LibraryAccess.target(body.visibility(), body.teamId())), access.viewer(u.getUsername())));
    }

    @PutMapping("/{id}")
    public ApiResponse<ScriptView> update(@PathVariable Long id,
                                          @RequestBody SaveRequest body,
                                          HttpServletRequest req) {
        SysUser u = operator(req);
        return ApiResponse.ok(toView(service.update(id,
            body == null ? null : body.name(),
            body == null ? null : body.description(),
            body == null ? null : body.script(),
            body == null ? null : body.groupName(),
            u.getUsername(), body == null ? null : LibraryAccess.target(body.visibility(), body.teamId()),
            body != null && (body.visibility() != null || body.teamId() != null)), access.viewer(u.getUsername())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        if (service.require(id, u.getUsername()).isSystem()) {
            sharedSettings.write(u, () -> service.deleteBuiltin(id));
        } else {
            service.delete(id, u.getUsername());
        }
        return ApiResponse.ok("deleted");
    }

    @PostMapping("/builtins/restore")
    public ApiResponse<Integer> restoreBuiltins(HttpServletRequest req) {
        int[] restored = {0};
        sharedSettings.write(operator(req), () -> restored[0] = service.restoreBuiltins());
        return ApiResponse.ok(restored[0]);
    }

    /** 复制一份给自己；内置脚本也能克隆，副本可以自由修改。 */
    @PostMapping("/{id}/clone")
    public ApiResponse<ScriptView> clone(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        return ApiResponse.ok(toView(service.clone(id, u.getUsername()), access.viewer(u.getUsername())));
    }

    /** 导入脚本包。同名跳过并回报，不覆盖本机已有脚本。 */
    @PostMapping("/import")
    public ApiResponse<ScriptLibraryService.ImportResult> importScripts(
        @RequestBody List<SaveRequest> body, HttpServletRequest req) {
        SysUser u = operator(req);
        List<ScriptLibrary> incoming = new ArrayList<>();
        if (body != null) {
            for (SaveRequest r : body) {
                if (r == null) {
                    continue;
                }
                ScriptLibrary s = new ScriptLibrary();
                s.setName(r.name());
                s.setDescription(r.description());
                s.setGroupName(r.groupName());
                s.setScript(r.script());
                incoming.add(s);
            }
        }
        return ApiResponse.ok(service.importAll(incoming, u.getUsername()));
    }

    private static ScriptView toView(ScriptLibrary x, LibraryAccess.Viewer viewer) {
        return new ScriptView(x.getId(), x.getName(), x.getDescription(), x.getGroupName(),
            x.isSystem(), x.getScript(), x.getCreatedBy(),
            x.getCreatedAt() == null ? null : x.getCreatedAt().toString(),
            x.getUpdatedAt() == null ? null : x.getUpdatedAt().toString(), x.getTeamId(),
            !x.isSystem() && viewer.canEdit(x.getOwnerId(), x.getTeamId()), !x.isSystem() && viewer.userId().equals(x.getOwnerId()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
