package com.aiops.script;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 在指定主机上执行脚本库里的脚本。
 *
 * <p>路径挂在主机下而不是脚本下：执行的是「某台主机做某件事」，
 * 主机使用权校验与别的托管操作保持一致。
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/scripts")
public class ScriptRunController {

    private final ScriptRunService service;
    private final UserRepositories.UserRepo userRepo;

    public ScriptRunController(ScriptRunService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @PostMapping("/{id}/run")
    public ApiResponse<Map<String, Object>> run(@PathVariable Long hostId,
                                                @PathVariable Long id,
                                                HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return ApiResponse.ok(service.run(hostId, id, u.getUsername()));
    }
}
