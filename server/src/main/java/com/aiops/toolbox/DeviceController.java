package com.aiops.toolbox;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 工具箱设备页：主机基础配置。 */
@RestController
@RequestMapping("/api/hosts/{hostId}/device")
public class DeviceController {

    private final DeviceService service;
    private final UserRepositories.UserRepo userRepo;

    public DeviceController(DeviceService service, UserRepositories.UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @GetMapping
    public ApiResponse<DeviceModels.DeviceInfo> info(@PathVariable Long hostId,
                                                     HttpServletRequest req) {
        return ApiResponse.ok(service.info(hostId, operator(req).getUsername()));
    }

    public record HostnameRequest(String hostname) {
    }

    @PostMapping("/hostname")
    public ApiResponse<String> setHostname(@PathVariable Long hostId,
                                           @RequestBody HostnameRequest body,
                                           HttpServletRequest req) {
        return ApiResponse.ok(service.setHostname(hostId,
            body == null ? null : body.hostname(), operator(req).getUsername()));
    }

    public record TimeZoneRequest(String timeZone) {
    }

    @PostMapping("/timezone")
    public ApiResponse<String> setTimeZone(@PathVariable Long hostId,
                                           @RequestBody TimeZoneRequest body,
                                           HttpServletRequest req) {
        return ApiResponse.ok(service.setTimeZone(hostId,
            body == null ? null : body.timeZone(), operator(req).getUsername()));
    }

    @PostMapping("/sync-time")
    public ApiResponse<String> syncTime(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.syncTime(hostId, operator(req).getUsername()));
    }

    public record NtpRequest(String server) {}

    @GetMapping("/swap")
    public ApiResponse<DeviceModels.SwapInfo> swapInfo(@PathVariable Long hostId, HttpServletRequest req) {
        return ApiResponse.ok(service.swapInfo(hostId, operator(req).getUsername()));
    }

    public record SwapRequest(java.math.BigDecimal sizeMb) {
        Integer exactSizeMb() {
            if (sizeMb == null) return null;
            try {
                return sizeMb.intValueExact();
            } catch (ArithmeticException error) {
                throw new BizException(400, "Swap 容量须为整数，不能截断小数或超出整数范围");
            }
        }
    }

    @PostMapping("/swap")
    public ApiResponse<String> setSwap(@PathVariable Long hostId, @RequestBody SwapRequest body,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.setSwap(hostId, body == null ? null : body.exactSizeMb(), operator(req).getUsername()));
    }

    @PutMapping("/ntp")
    public ApiResponse<Void> setNtp(@PathVariable Long hostId, @RequestBody NtpRequest body,
                                   HttpServletRequest req) {
        service.setNtp(hostId, body == null ? null : body.server(), operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    public record PasswordRequest(String username, String password) {
        @Override public String toString() { return "PasswordRequest[password=<已隐藏>]"; }
    }

    @PostMapping("/password")
    public ApiResponse<Void> changePassword(@PathVariable Long hostId, @RequestBody PasswordRequest body,
                                           HttpServletRequest req) {
        service.changePassword(hostId, body == null ? null : body.username(),
            body == null ? null : body.password(), operator(req).getUsername());
        return ApiResponse.ok(null);
    }

    public record HostsRequest(String content) {
    }

    @PutMapping("/hosts")
    public ApiResponse<String> writeHosts(@PathVariable Long hostId,
                                          @RequestBody HostsRequest body,
                                          HttpServletRequest req) {
        return ApiResponse.ok(service.writeHosts(hostId,
            body == null ? null : body.content(), operator(req).getUsername()));
    }

    public record DnsRequest(String dns) {
    }

    @PutMapping("/dns")
    public ApiResponse<String> setDns(@PathVariable Long hostId,
                                      @RequestBody DnsRequest body,
                                      HttpServletRequest req) {
        return ApiResponse.ok(service.setDns(hostId,
            body == null ? null : body.dns(), operator(req).getUsername()));
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }
}
