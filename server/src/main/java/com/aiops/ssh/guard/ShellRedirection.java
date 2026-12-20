package com.aiops.ssh.guard;


/** Classifies output redirection without changing the original command. */
final class ShellRedirection {
    private ShellRedirection() {}

    // 重定向必须按 shell 真实语义逐个解析，不能「见到 > 就当覆盖」：
    // >&1 / 2>&1 是描述符复制，/dev/null 是丢弃，都不落盘。
    // 否则 `cat x 2>/dev/null` 这类常见写法会被判成危险命令。
    // 覆盖 `>` 按危险处理（`echo x > /etc/nginx/nginx.conf` 一秒毁配置），追加 `>>` 按普通写。
    //
    // 这里只回答「这条命令有没有写盘、是覆盖还是追加」，不关心写到哪。
    // 「写到哪、那个路径敏不敏感」是 DeployPolicy.judgeRedirect 的职责，它在分词之后
    // 按 token 取目标路径。两处输入不同（原始串 vs 已切好的词），不要合并。
    static Redirection detectRedirection(String cmd) {
        Redirection worst = Redirection.NONE;
        char quote = 0;

        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (quote != 0) {
                // 双引号内的 \" 不结束引号，否则后面引号内的 > 会被误当成重定向。
                if (c == '\\' && quote == '"' && i + 1 < cmd.length()) {
                    i++;
                    continue;
                }
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            // 引号外的 \> 是字面大于号，不是重定向；不跳过它还会把紧随的字符
            // 当成重定向目标，凭空造出一个写盘判定。
            if (c == '\\' && i + 1 < cmd.length()) {
                i++;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c != '>') {
                continue;
            }

            int j = i + 1;
            boolean append = j < cmd.length() && cmd.charAt(j) == '>';
            if (append) {
                j++;
            }

            while (j < cmd.length() && Character.isWhitespace(cmd.charAt(j))) {
                j++;
            }
            if (j >= cmd.length()) {
                break;
            }

            char next = cmd.charAt(j);
            if (next == '&') {
                if (j + 1 < cmd.length() && Character.isDigit(cmd.charAt(j + 1))) {
                    i = j;
                    continue;
                }
            }

            String target = readTarget(cmd, j);
            if (isDiscardTarget(target)) {
                i = j;
                continue;
            }

            Redirection thisOne = append ? Redirection.APPEND : Redirection.OVERWRITE;
            if (thisOne == Redirection.OVERWRITE) {
                return Redirection.OVERWRITE;
            }
            worst = Redirection.APPEND;
            i = j;
        }
        return worst;
    }

    static String readTarget(String cmd, int from) {
        int k = from;
        if (k < cmd.length() && (cmd.charAt(k) == '\'' || cmd.charAt(k) == '"')) {
            char q = cmd.charAt(k++);
            int start = k;
            while (k < cmd.length() && cmd.charAt(k) != q) {
                k++;
            }
            return cmd.substring(start, Math.min(k, cmd.length()));
        }
        int start = k;
        while (k < cmd.length() && !Character.isWhitespace(cmd.charAt(k))
            && cmd.charAt(k) != '|' && cmd.charAt(k) != ';' && cmd.charAt(k) != '&') {
            k++;
        }
        return cmd.substring(start, k);
    }

    static boolean isDiscardTarget(String target) {
        if (target == null || target.isBlank()) {
            return false;
        }
        String t = target.strip();
        return t.equals("/dev/null") || t.equals("/dev/stdout") || t.equals("/dev/stderr")
            || t.startsWith("/dev/fd/") || t.equals("/dev/tty");
    }

    enum Redirection {
        NONE,
        APPEND,
        OVERWRITE
    }
}
