package com.aiops.user;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

@RestController
@RequestMapping("/api/users/me/avatar")
public class UserAvatarController {
    private final UserAvatarService avatars;
    private final UserRepositories.UserRepo users;

    public UserAvatarController(UserAvatarService avatars, UserRepositories.UserRepo users) {
        this.avatars = avatars;
        this.users = users;
    }

    private SysUser owner(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        SysUser user = AuthInterceptor.currentUser(request, users);
        if (user == null || !Integer.valueOf(1).equals(user.getStatus()))
            throw new BizException(401, "登录状态已失效，请重新登录");
        String expected = request.getParameter("expectedAccount");
        if (expected != null && !expected.equals(user.getUsername()))
            throw new BizException(409, "登录账号已变化，请刷新个人资料后重试");
        return user;
    }

    @GetMapping
    public ApiResponse<UserAvatarService.View> read(HttpServletRequest request, HttpServletResponse response) {
        return ApiResponse.ok(avatars.read(owner(request, response)));
    }

    @PutMapping
    public ApiResponse<UserAvatarService.View> upload(HttpServletRequest request, HttpServletResponse response) throws IOException {
        Long id = owner(request, response).getId();
        byte[] image = UserAvatarService.normalize(request.getInputStream(), request.getContentLengthLong(), request.getContentType());
        return ApiResponse.ok(avatars.replace(id, image));
    }

    @DeleteMapping
    public ApiResponse<UserAvatarService.View> remove(HttpServletRequest request, HttpServletResponse response) {
        return ApiResponse.ok(avatars.replace(owner(request, response).getId(), null));
    }
}
