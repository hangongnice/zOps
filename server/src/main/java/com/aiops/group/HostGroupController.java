package com.aiops.group;

import com.aiops.common.ApiResponse;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 业务对象（主机分组）的读写接口。登录即可使用，只能操作自己创建的对象。 */
@RestController
@RequestMapping("/api/host-groups")
public class HostGroupController {

    private final HostGroupService service;

    public HostGroupController(HostGroupService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(HttpServletRequest req) {
        return ApiResponse.ok(service.list(operator(req)));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody HostGroupService.Request body,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.create(body, operator(req)));
    }

    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(@PathVariable Long id,
                                                   @RequestBody HostGroupService.Request body,
                                                   HttpServletRequest req) {
        return ApiResponse.ok(service.update(id, body, operator(req)));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        service.delete(id, operator(req));
        return ApiResponse.ok(null);
    }

    private static String operator(HttpServletRequest req) {
        return (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
    }
}
