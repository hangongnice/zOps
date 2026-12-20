package com.aiops.gateway;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/message-gateway/weixin/qr")
public class WeixinBindingController {
    public record Pin(String pin) {
        @Override public String toString() { return "微信验证码"; }
    }
    private final WeixinGateway weixin;
    private final UserRepositories.UserRepo users;
    public WeixinBindingController(WeixinGateway weixin, UserRepositories.UserRepo users) {
        this.weixin = weixin; this.users = users;
    }
    private Long owner(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        var user = AuthInterceptor.currentUser(request,users);
        if (user == null) throw new BizException(401,"请先登录");
        if (!Integer.valueOf(1).equals(user.getStatus())) throw new BizException(403,"账号不可用");
        return user.getId();
    }
    @PostMapping
    public ApiResponse<WeixinGateway.Qr> create(HttpServletRequest request,HttpServletResponse response) {
        return ApiResponse.ok(weixin.start(owner(request,response)));
    }
    @GetMapping("/{ticket}")
    public ApiResponse<WeixinGateway.Qr> poll(@PathVariable String ticket, HttpServletRequest request,HttpServletResponse response) {
        return ApiResponse.ok(weixin.pollBinding(owner(request,response),ticket,null));
    }
    @PostMapping("/{ticket}/pin")
    public ApiResponse<WeixinGateway.Qr> pin(@PathVariable String ticket,@RequestBody Pin body,HttpServletRequest request,HttpServletResponse response) {
        Long owner = owner(request,response);
        if (body == null || body.pin() == null) throw new BizException(400,"请输入手机显示的数字验证码");
        return ApiResponse.ok(weixin.pollBinding(owner,ticket,body.pin()));
    }
}
