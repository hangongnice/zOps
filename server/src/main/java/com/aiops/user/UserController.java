package com.aiops.user;

import lombok.Getter;
import lombok.Setter;

import com.aiops.repo.UserRepositories;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
/** 账号管理接口，外加「我的信息」和「改自己的密码」。 */
@RestController
@RequestMapping("/api/users")
public class UserController {
    private final UserService userService;
    private final UserRepositories.UserRepo userRepo;
    /** 可选注入：单测不装配时按团队版处理（与历史行为一致）。 */
    /** 有效身份判定：个人版不暴露角色，遗留 ADMIN 数据不产生特权。 */
    private final IdentityPolicy identity;

    @org.springframework.beans.factory.annotation.Autowired
    public UserController(UserService userService, UserRepositories.UserRepo userRepo,
                          IdentityPolicy identity) {
        this.userService = userService;
        this.userRepo = userRepo;
        this.identity = identity;
    }

    /** 单测兼容：不装配策略时按团队版真实角色处理。 */
    public UserController(UserService userService, UserRepositories.UserRepo userRepo) {
        this(userService, userRepo, null);
    }

    private boolean effectiveAdmin(SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && SysUser.ROLE_ADMIN.equals(u.getRole()));
    }

    private String effectiveRole(SysUser u) {
        return identity != null
            ? identity.effectiveRole(u)
            : (u == null ? SysUser.ROLE_USER : u.getRole());
    }

    @GetMapping("/me")
    public ApiResponse<MeView> me(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        // 个人版不暴露角色：有效身份固定 USER / admin=false，遗留 ADMIN 数据不外泄
        return ApiResponse.ok(new MeView(u.getId(), u.getUsername(),
            u.getNickname() == null ? u.getUsername() : u.getNickname(),
            effectiveRole(u), effectiveAdmin(u),
            u.getMustChangePassword() != null && u.getMustChangePassword() == 1, false,
            u.getEmail(), u.isTeamSelectionRequired()));
    }

    public record UpdateProfileRequest(
            @NotBlank(message = "请输入昵称")
            @Size(max = 64, message = "昵称最长 64 个字符")
            String nickname
    ) {
        @Override public String toString() { return "UpdateProfileRequest"; }
    }

    @PutMapping("/me")
    public ApiResponse<MeView> updateOwnProfile(@Valid @RequestBody UpdateProfileRequest req,
                                                HttpServletRequest httpReq) {
        String username = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);
        userService.updateOwnNickname(username, req.nickname());
        // 资料已变更：同一请求里缓存的用户实体是旧值，必须丢弃后重查。
        httpReq.removeAttribute(AuthInterceptor.ATTR_USER);
        return me(httpReq);
    }

    /** 当前登录者的只读视图；布尔字段名保持 admin / mustChangePassword。 */
    public record MeView(Long id, String username, String nickname, String role,
                         boolean admin, boolean mustChangePassword, boolean owner, String email, boolean teamSelectionRequired) {
    }

    public record ChangeEmailRequest(
        @NotBlank(message = "请输入邮箱地址")
        @Size(max = 120, message = "邮箱地址最长 120 个字符") String email,
        @NotBlank(message = "请输入当前密码")
        @Size(max = 64, message = "密码最长 64 个字符") String password) {
    }

    /** 只修改登录者自己的绑定邮箱，不能在请求中指定其他账号。 */
    @PutMapping("/me/email")
    public ApiResponse<MeView> changeOwnEmail(@Valid @RequestBody ChangeEmailRequest body,
                                              HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        userService.changeOwnEmail(u.getUsername(), body.email(), body.password());
        req.removeAttribute(AuthInterceptor.ATTR_USER);
        return me(req);
    }

    public static class ChangePasswordRequest {
        @Getter @Setter
        @NotBlank(message = "请输入当前密码")
        private String oldPassword;

        @Getter @Setter
        @NotBlank(message = "请输入新密码")
        @Size(min = 4, max = 64, message = "新密码长度需在 4~64 之间")
        private String newPassword;

        public ChangePasswordRequest() {
        }

        public ChangePasswordRequest(String oldPassword, String newPassword) {
            this.oldPassword = oldPassword;
            this.newPassword = newPassword;
        }
    }

    @PostMapping("/me/password")
    public ApiResponse<Void> changeOwnPassword(@Valid @RequestBody ChangePasswordRequest req,
                                               HttpServletRequest httpReq) {
        String username = (String) httpReq.getAttribute(AuthInterceptor.ATTR_USERNAME);
        userService.changeOwnPassword(username, req.getOldPassword(), req.getNewPassword());
        return ApiResponse.ok(null);
    }

    @GetMapping
    public ApiResponse<List<UserService.UserView>> list(HttpServletRequest req) {
        requireAdmin(req);
        return ApiResponse.ok(userService.list());
    }

    @PostMapping
    public ApiResponse<UserService.UserView> create(
        @Valid @RequestBody UserService.CreateUserRequest req, HttpServletRequest httpReq) {
        String operator = requireAdmin(httpReq);
        return ApiResponse.ok(userService.create(req, operator));
    }

    @PutMapping("/{id}")
    public ApiResponse<UserService.UpdateResult> update(
        @PathVariable Long id,
        @Valid @RequestBody UserService.UpdateUserRequest req,
        HttpServletRequest httpReq) {
        String operator = requireAdmin(httpReq);
        return ApiResponse.ok(userService.update(id, req, operator));
    }

    @PostMapping("/{id}/password")
    public ApiResponse<Void> resetPassword(@PathVariable Long id,
                                           @Valid @RequestBody UserService.ResetPasswordRequest req,
                                           HttpServletRequest httpReq) {
        String operator = requireAdmin(httpReq);
        userService.resetPassword(id, req.getNewPassword(), operator);
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest httpReq) {
        String operator = requireAdmin(httpReq);
        userService.delete(id, operator);
        return ApiResponse.ok(null);
    }

    private String requireAdmin(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        if (!effectiveAdmin(u)) {
            throw new BizException(403, "只有管理员可以进行账号管理");
        }
        return u.getUsername();
    }
}
