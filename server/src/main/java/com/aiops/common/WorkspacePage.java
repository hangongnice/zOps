package com.aiops.common;

import java.util.Set;

/** Only application pages receive the workspace shell; API and static-resource errors stay distinct. */
public final class WorkspacePage {
    private WorkspacePage() {}

    // Verified against the Vue router by workspacePages.test.ts.
    private static final Set<String> PAGES = Set.of(
        "/", "/alerts", "/analytics", "/approvals", "/apps",
        "/audit", "/automation-runs", "/clusters", "/containers", "/database-wall",
        "/databases", "/deploy-grants", "/diagnose", "/disks", "/experts",
        "/file-share", "/firewall", "/groups", "/host-exec", "/hosts",
        "/inspection", "/inspection-policies", "/k8s", "/login", "/memory",
        "/model-settings", "/models", "/monitor", "/monitor-wall", "/notices",
        "/notifications", "/overview", "/permissions", "/platform", "/processes",
        "/punishments", "/register", "/releases", "/reset-password", "/schedules",
        "/script-library", "/security", "/service-management", "/settings", "/ssh-management",
        "/team-overview", "/teams", "/terminal", "/terminal-sessions", "/toolbox",
        "/users", "/versions", "/vms", "/website-clusters", "/websites",
        "/websites/caddy", "/websites/certificates", "/websites/runtimes", "/websites/templates", "/welcome"
    );

    public static boolean supports(String uri) {
        return PAGES.contains(uri);
    }

    public static String missing(boolean team) {
        // Never insert the requested path, query or Host header into the response.
        return """
            <!doctype html>
            <html lang="zh-CN"><head>
            <meta charset="utf-8">
            <base href="__ROOT__">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="robots" content="noindex,nofollow">
            <title>页面不存在 · 智维</title>
            <link rel="icon" type="image/svg+xml" href="favicon-blue.svg">
            <style>
              :root{color-scheme:light dark;--bg:#f3f6fa;--ink:#142744;--line:#d3dff2;--paper:#fff;--muted:#4e6481;--accent:#184bc9}
              @media(prefers-color-scheme:dark){:root{--bg:#101216;--ink:#eaf0fa;--line:#333e54;--paper:#1b202a;--muted:#b9c9e4;--accent:#99baff}}
              body{margin:0;min-height:100vh;display:grid;place-items:center;background:var(--bg);color:var(--ink);font:16px/1.65 system-ui,sans-serif}
              main{margin:18px;padding:clamp(24px,5vw,48px);border:1px solid var(--line);border-radius:20px;background:var(--paper);max-width:480px;box-shadow:0 16px 50px #0b24570a}
              header{display:flex;align-items:center;gap:12px;color:var(--accent);font-weight:650}
              h1{margin:28px 0 4px;font-size:26px} p{margin:0 0 24px;color:var(--muted)}
              a{display:inline-block;padding:10px 18px;border-radius:10px;color:white;background:#1e55ce;text-decoration:none;font-weight:600}
              a:focus-visible{outline:3px solid var(--accent);outline-offset:4px}
            </style></head>
            <body><main><header><img src="favicon-blue.svg" width="34" height="34" alt="">智维 · 404</header>
            <h1>页面不存在</h1><p>链接可能已失效。请检查地址，或返回当前工作空间。</p>
            <a href="./">返回工作台</a></main></body></html>
            """.replace("__ROOT__",team ? "/team-edition/" : "/");
    }
}
