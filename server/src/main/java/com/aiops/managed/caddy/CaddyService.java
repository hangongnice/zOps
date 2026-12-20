package com.aiops.managed.caddy;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class CaddyService {
    public record Form(
            String name, String domain, String upstream, String scheme, String revision) {}

    public record DeleteForm(String revision) {}

    public record Site(
            String name, String domain, String upstream, String scheme, String revision) {}

    public record State(
            boolean installed,
            String version,
            String active,
            boolean ready,
            String reason,
            List<Site> sites,
            int unknownFiles,
            boolean canWrite) {}

    private final ManagedExecutor exec;
    private final ObjectMapper json;
    private final String script;

    public CaddyService(ManagedExecutor exec, ObjectMapper json) {
        this.exec = exec;
        this.json = json;
        try (var in = new ClassPathResource("scripts/caddy-managed.py").getInputStream()) {
            script = Base64.getEncoder().encodeToString(in.readAllBytes());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Missing Caddy managed script", e);
        }
    }

    static void validate(Form form) {
        if (form == null
                || form.name == null
                || !form.name.matches("[a-z][a-z0-9-]{0,39}")
                || form.domain == null
                || form.domain.length() > 253
                || !form.domain.matches(
                        "(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
                || !List.of("http", "https").contains(form.scheme == null ? "" : form.scheme))
            throw new BizException(400, "请提供有效站点名称、完整域名与HTTP(S)协议");
        try {
            var uri = URI.create(form.upstream == null ? "" : form.upstream);
            if ((!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || !List.of("", "/").contains(uri.getRawPath())
                    || uri.getPort() == 0
                    || uri.getPort() > 65535
                    || form.upstream.length() > 300) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new BizException(400, "上游应为不含账号、路径或查询参数的HTTP(S)地址");
        }
        if (form.revision != null && !form.revision.matches("[a-f0-9]{64}"))
            throw new BizException(400, "配置版本无效，请刷新站点");
    }

    private String command(Map<String, Object> data) {
        String input = Base64.getEncoder().encodeToString(json.writeValueAsBytes(data));
        return "python3 -c 'import base64;exec(base64.b64decode(\""
                + script
                + "\"))' '"
                + input
                + "'";
    }

    private State parse(String raw, boolean canWrite) {
        try {
            var root = json.readTree(raw == null ? "" : raw.strip());
            if (root.has("error")) throw new BizException(409, root.path("error").asString());
            if (!root.has("installed") || !root.has("sites") || !root.path("sites").isArray())
                throw new IllegalArgumentException();
            var sites = new ArrayList<Site>();
            for (var row : root.path("sites")) sites.add(json.treeToValue(row, Site.class));
            return new State(
                    root.path("installed").asBoolean(),
                    root.path("version").asString(),
                    root.path("active").asString(),
                    root.path("ready").asBoolean() && canWrite,
                    root.path("reason").asString(),
                    sites,
                    root.path("unknownFiles").asInt(),
                    canWrite);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BizException(502, "无法完整读取Caddy状态，请确认目标主机已安装Python3且连接正常");
        }
    }

    public State state(long hostId, String actor) {
        var h = exec.require(hostId, actor);
        boolean writable = false;
        try {
            exec.assertManageable(hostId, actor);
            writable = true;
        } catch (BizException ignored) {
        }
        return parse(
                exec.read(
                        h,
                        actor,
                        "读取Caddy站点状态",
                        ManagedSource.WEBSITE,
                        command(Map.of("operation", "state"))),
                writable);
    }

    public State save(long hostId, String actor, String name, Form form) {
        validate(form);
        if (name != null && !name.equals(form.name)) throw new BizException(400, "站点名称不能修改");
        if (name != null && form.revision == null) throw new BizException(400, "编辑站点必须提供当前配置版本");
        exec.assertManageable(hostId, actor);
        var h = exec.require(hostId, actor);
        if (h.getHostKeyFp() == null || h.getHostKeyFp().isBlank())
            throw new BizException(409, "请先验证主机SSH身份");
        var data = new LinkedHashMap<String, Object>();
        data.put("operation", name == null ? "create" : "update");
        data.put("name", form.name);
        data.put("domain", form.domain);
        data.put("upstream", form.upstream);
        data.put("scheme", form.scheme);
        if (form.revision != null) data.put("revision", form.revision);
        var scriptInput =
                ("#!/bin/bash\nset -e\n" + command(data) + "\n").getBytes(StandardCharsets.UTF_8);
        return parse(
                exec.runAdminScript(
                        hostId,
                        actor,
                        h.getHostKeyFp(),
                        h.getTeamId(),
                        "校验并更新Caddy反向代理站点",
                        ManagedSource.WEBSITE,
                        scriptInput,
                        90),
                true);
    }

    public State remove(long hostId, String actor, String name, DeleteForm form) {
        if (name == null
                || !name.matches("[a-z][a-z0-9-]{0,39}")
                || form == null
                || form.revision == null
                || !form.revision.matches("[a-f0-9]{64}"))
            throw new BizException(400, "删除需要有效站点名称与当前配置版本，请刷新后确认");
        exec.assertManageable(hostId, actor);
        var h = exec.require(hostId, actor);
        if (h.getHostKeyFp() == null || h.getHostKeyFp().isBlank())
            throw new BizException(409, "请先验证主机SSH身份");
        byte[] input =
                ("#!/bin/bash\nset -e\n"
                                + command(
                                        Map.of(
                                                "operation",
                                                "delete",
                                                "name",
                                                name,
                                                "revision",
                                                form.revision))
                                + "\n")
                        .getBytes(StandardCharsets.UTF_8);
        return parse(
                exec.runAdminScript(
                        hostId,
                        actor,
                        h.getHostKeyFp(),
                        h.getTeamId(),
                        "删除Caddy平台代理站点 " + name,
                        ManagedSource.WEBSITE,
                        input,
                        90),
                true);
    }
}
