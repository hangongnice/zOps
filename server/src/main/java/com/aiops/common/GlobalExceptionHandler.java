package com.aiops.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 把各类异常统一转成 ApiResponse 格式，避免前端拿到一堆 HTML 报错页。
 *
 * <p><b>HTTP 状态码与 body 里的 code 保持一致</b>。以前一律回 200、只在 body 里放
 * 错误码 —— 监控、反向代理、WAF 看到的是「100% 成功率」，而真实情况是登录失败、
 * 越权、限流全被记成成功；{@code 429「并发已满」}这类本该被限流器识别的响应
 * 也混在 200 里。body 结构保持不变，前端照旧按 {@code code} 判断即可。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException e) {
        return respond(e.getCode(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException e) {
        List<org.springframework.validation.FieldError> errors =
            e.getBindingResult().getFieldErrors();
        String msg = "请求参数不合法";
        if (!errors.isEmpty()) {
            org.springframework.validation.FieldError first = errors.get(0);
            // 只回中文提示，不把 Java 字段名（name / host / username）泄漏到界面；
            // 定位具体输入框由前端表单校验负责。
            msg = first.getDefaultMessage() == null
                ? "请求参数不合法" : first.getDefaultMessage();
        }
        return respond(400, msg);
    }

    /**
     * 路径/查询参数类型不匹配（例如 /api/host-groups/None 要的是数字）属于客户端输入错误，
     * 回 400；落到通用处理器会变成「服务端出错了」，既误导用户也污染日志。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return respond(400, "参数格式不正确：" + e.getName());
    }

    /** 请求体不是合法 JSON / 编码不合法，同样是客户端错误。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException e) {
        return respond(400, "请求内容格式不正确");
    }

    /**
     * 唯一键冲突之类的完整性约束失败。
     *
     * <p>不单独处理的话会落到兜底分支变成 500，用户只看到「服务端出错了」，
     * 不知道是「名字被占用」。现在回 409 并给出可读原因。
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleIntegrity(DataIntegrityViolationException e) {
        String msg = "数据冲突，请检查名称或编号是否已被使用";
        String cause = rootMessage(e).toLowerCase(java.util.Locale.ROOT);
        if (cause.contains("username")) {
            msg = "这个账号名已被使用";
        } else if (cause.contains("host") && cause.contains("unique")) {
            msg = "这台主机已经登记过了";
        }
        log.warn("数据完整性约束冲突：{}", msg);
        return respond(409, msg);
    }

    /**
     * 未匹配到任何接口：这是 404，不是服务端故障。
     *
     * <p>不处理的话会落到下面的兜底分支，把「路径写错了」记成 ERROR 级「未处理异常」
     * 并返回 500 —— 前端无法区分「接口不存在」和「后端炸了」，日志也被污染。
     */
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<?> handleNoResource(NoResourceFoundException e, jakarta.servlet.http.HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        String accept = req.getHeader("Accept");
        if (accept != null && accept.contains("text/html") && !path.startsWith("/api/")
                && !path.startsWith("/assets/") && !path.startsWith("/ws/") && !path.contains(".")) {
            return ResponseEntity.status(404).header("Cache-Control","no-store")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/html;charset=UTF-8"))
                .body(WorkspacePage.missing(teamWorkspace));
        }
        return respond(404, "接口不存在");
    }

    /**
     * 路径存在、但用的 HTTP 方法不对（例如 GET 一个只声明了 PUT 的接口）。
     *
     * <p>和 404 同一个道理：不单独处理就会落到兜底分支，把「方法用错了」记成
     * ERROR 级「未处理异常」并回 500 —— 前端分不清「接口不存在」「方法不对」
     * 和「后端炸了」，日志也被污染。实测 {@code GET /api/users/1} 就是因此回 500。
     *
     * <p>405 按规范必须带 {@code Allow} 头，这里一并补上。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupported(
        HttpRequestMethodNotSupportedException e) {
        Set<HttpMethod> allowed = e.getSupportedHttpMethods();
        boolean hasAllowed = allowed != null && !allowed.isEmpty();
        String msg = "这个接口不支持 " + e.getMethod() + " 请求";
        if (hasAllowed) {
            msg += "，只支持 " + allowed.stream().map(HttpMethod::name).sorted()
                .collect(Collectors.joining("、"));
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        if (hasAllowed) {
            builder = builder.allow(allowed.toArray(new HttpMethod[0]));
        }
        return builder.body(ApiResponse.error(405, msg));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleAny(Exception e) {
        // 细节只进日志，不回响应体：异常原文可能带内部类名、文件路径、SQL 片段，
        // 泄漏给客户端既难看又给了探测线索。客户端只需要知道「服务端出错了」。
        log.error("未处理异常", e);
        return respond(500, "服务端出错了，请稍后重试或查看服务端日志");
    }

    /**
     * 业务码 → HTTP 状态码。
     *
     * <p>只映射有明确语义的码（4xx / 5xx）；其余（0、1 之类的自定义码）
     * 一律回 200，避免把「操作成功但带个提示码」变成错误响应。
     */
    private static ResponseEntity<ApiResponse<Void>> respond(int code, String message) {
        HttpStatus status = HttpStatus.resolve(code);
        if (status == null || !status.is4xxClientError() && !status.is5xxServerError()) {
            status = HttpStatus.OK;
        }
        return ResponseEntity.status(status).body(ApiResponse.error(code, message));
    }

    private static String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String m = cur.getMessage();
        return m == null ? "" : m;
    }
}
