package com.aiops.workspace;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作区：会话分组。每个账号只能看到和管理自己的工作区。
 *
 * <p>删除工作区不会删掉里面的会话 —— 它们会回到「未分组」，避免误删历史。
 */
@RestController
@RequestMapping("/api/workspaces")
public class WorkspaceController {

    /** 单个账号最多建多少个工作区：防止被当成无限标签用。 */
    private static final int MAX_PER_USER = 20;

    private final SessionRepositories.WorkspaceRepo repo;
    private final UserRepositories.UserRepo userRepo;
    private final SessionRepositories.SessionRepo sessions;

    public WorkspaceController(SessionRepositories.WorkspaceRepo repo,
                               UserRepositories.UserRepo userRepo, SessionRepositories.SessionRepo sessions) {
        this.repo = repo;
        this.userRepo = userRepo;
        this.sessions = sessions;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(HttpServletRequest http) {
        SysUser user = requireUser(http);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Workspace w : repo.findByOwnerIdOrderByIdAsc(user.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", w.getId());
            m.put("name", w.getName());
            out.add(m);
        }
        return ApiResponse.ok(out);
    }

    @PostMapping
    @Transactional
    public ApiResponse<Map<String, Object>> create(@RequestBody Map<String, String> body,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        String name = cleanName(body.get("name"));
        userRepo.lockById(user.getId()).orElseThrow(() -> new BizException(401, "账号不可用"));
        // 锁定读取最新已提交的分组，避免 MySQL REPEATABLE READ 复用等待锁前的旧快照。
        List<Workspace> existing = repo.lockByOwner(user.getId());
        if (existing.size() >= MAX_PER_USER) {
            throw new BizException(400, "最多只能创建 " + MAX_PER_USER + " 个工作区");
        }
        if (existing.stream().anyMatch(w -> w.getName().equalsIgnoreCase(name))) {
            throw new BizException(409, "已经有同名工作区了");
        }
        Workspace w = new Workspace();
        w.setName(name);
        w.setOwnerId(user.getId());
        repo.save(w);
        return ApiResponse.ok(Map.of("id", w.getId(), "name", w.getName()));
    }

    @PutMapping("/{id}")
    @Transactional
    public ApiResponse<Map<String, Object>> rename(@PathVariable Long id,
                                                   @RequestBody Map<String, String> body,
                                                   HttpServletRequest http) {
        SysUser user = requireUser(http);
        userRepo.lockById(user.getId()).orElseThrow(() -> new BizException(401, "账号不可用"));
        Workspace w = repo.findByIdAndOwnerId(id, user.getId())
            .orElseThrow(() -> new BizException(404, "找不到这个工作区"));
        String name = cleanName(body.get("name"));
        if (repo.lockByOwner(user.getId()).stream().anyMatch(other ->
                !other.getId().equals(id) && other.getName().equalsIgnoreCase(name))) {
            throw new BizException(409, "已经有同名工作区了");
        }
        w.setName(name);
        w.setUpdatedAt(Instant.now());
        repo.save(w);
        return ApiResponse.ok(Map.of("id", w.getId(), "name", w.getName()));
    }

    /**
     * 删除工作区。
     *
     * <p>只删分组本身，不删会话 —— 那些会话的 workspace_id 会变成 NULL，
     * 回到「未分组」。删历史是不可逆的，不该由删分组顺带做掉。
     */
    @DeleteMapping("/{id}")
    @Transactional
    public ApiResponse<Map<String, Object>> delete(@PathVariable Long id, HttpServletRequest http) {
        SysUser user = requireUser(http);
        userRepo.lockById(user.getId()).orElseThrow(() -> new BizException(401, "账号不可用"));
        Workspace w = repo.findByIdAndOwnerId(id, user.getId())
            .orElseThrow(() -> new BizException(404, "找不到这个工作区"));
        sessions.clearWorkspace(id);
        repo.delete(w);
        return ApiResponse.ok(Map.of("id", id));
    }

    private static String cleanName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BizException(400, "工作区名称不能为空");
        }
        if (name.length() > 32) {
            throw new BizException(400, "名称最多 32 个字");
        }
        return name;
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
