package com.aiops.database;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 只读 SQL 的准入判断。
 *
 * <p>这是平台里唯一「外部输入会进命令行」的地方，因此采取 fail-closed 的最小词法校验：
 * 只允许 SELECT / SHOW / DESC / DESCRIBE，其余语句、注释、多语句、文件/锁/赋值、
 * 以及不在小型纯只读函数白名单里的函数调用一律拒绝。
 *
 * <p>这里不是完整 SQL 解析器。真正的兜底仍然是「数据库账号本身只有只读权限」，
 * 外加客户端禁止元命令（--binary-mode）与服务端语句超时。
 */
public final class DatabaseSqlGuard {

    static final int MAX_LENGTH = 4000;

    /** 只有这四类语句能进入词法校验。 */
    private static final Set<String> ALLOWED_STATEMENTS = Set.of("select", "show", "desc", "describe");

    /**
     * 小型纯只读函数白名单。
     *
     * <p>白名单是 fail-closed 的关键：不在这里的函数一律拒绝，而不是靠不断补黑名单。
     * 覆盖课程设计里常用的聚合、字符串、日期与 JSON 读取函数；写函数、锁函数、
     * 文件函数、复制/管理函数均不在此列。
     */
    private static final Set<String> ALLOWED_FUNCTIONS = Set.of(
        // 聚合 / 数值
        "count", "sum", "avg", "min", "max", "abs", "ceil", "ceiling", "floor", "round",
        "truncate", "mod", "pow", "power", "sqrt", "exp", "ln", "log", "log2", "log10",
        "greatest", "least", "sign", "random", "rand", "degrees", "radians", "pi",
        // 空值 / 条件
        "coalesce", "ifnull", "nullif", "if", "isnull", "nvl", "nvl2", "decode", "case",
        // 字符串
        "concat", "concat_ws", "length", "char_length", "character_length", "octet_length",
        "lower", "upper", "lcase", "ucase", "trim", "ltrim", "rtrim", "btrim",
        "substring", "substr", "left", "right", "replace", "locate", "instr", "position",
        "lpad", "rpad", "repeat", "reverse", "space", "strcmp", "format", "field", "elt",
        "find_in_set", "substring_index", "split_part", "regexp_replace", "regexp_match",
        "initcap", "ascii", "ord", "char", "quote", "hex", "unhex", "bin", "oct",
        "md5", "sha1", "sha2", "crc32", "encode",
        // 日期时间
        "date", "time", "timestamp", "now", "current_timestamp", "current_date",
        "current_time", "localtime", "localtimestamp", "curdate", "curtime", "sysdate",
        "utc_timestamp", "unix_timestamp", "from_unixtime", "date_format", "str_to_date",
        "year", "month", "day", "hour", "minute", "second", "dayofweek", "dayofmonth",
        "dayofyear", "week", "quarter", "last_day", "datediff", "timediff", "date_add",
        "date_sub", "adddate", "subdate", "extract", "date_trunc", "date_part", "age",
        "to_char", "to_date", "to_timestamp", "to_number", "make_date", "make_interval",
        // 类型转换
        "cast", "convert", "pg_typeof",
        // JSON 读取（只读）
        "json_extract", "json_unquote", "json_length", "json_keys", "json_type", "json_valid",
        "json_object", "json_array", "json_quote", "json_contains", "json_search",
        "json_build_object", "jsonb_build_object", "json_agg", "jsonb_agg",
        "json_extract_path_text", "jsonb_extract_path_text", "row_to_json",
        "array_length", "array_agg", "string_agg",
        // 元信息（只读）
        "database", "schema", "user", "current_user", "session_user", "version",
        "connection_id", "found_rows", "row_count", "current_database", "current_schema",
        // 窗口函数
        "row_number", "rank", "dense_rank", "percent_rank", "cume_dist", "ntile",
        "lag", "lead", "first_value", "last_value", "nth_value"
    );

    /** 后面跟括号但不是函数的 SQL 关键字 / 类型名。 */
    private static final Set<String> NON_FUNCTION_PAREN = Set.of(
        "in", "exists", "values", "select", "from", "where", "and", "or", "not", "over",
        "partition", "by", "order", "group", "having", "limit", "offset", "join", "on",
        "using", "as", "case", "when", "then", "else", "end", "distinct", "all", "any",
        "some", "between", "like", "ilike", "is", "null", "true", "false", "asc", "desc",
        "union", "intersect", "except", "window", "filter", "within", "array", "row",
        "interval", "escape", "collate", "natural", "cross", "inner", "outer", "full",
        "left", "right", "lateral", "only", "fetch", "for", "share", "update", "lock",
        // 类型名（CAST / 列定义里会出现）
        "tinyint", "smallint", "mediumint", "int", "integer", "bigint", "decimal",
        "numeric", "float", "double", "real", "char", "varchar", "text", "tinytext",
        "mediumtext", "longtext", "binary", "varbinary", "blob", "date", "datetime",
        "timestamp", "time", "year", "json", "boolean", "bool", "bit", "enum", "set",
        "uuid", "bytea", "serial", "bigserial", "smallserial", "money"
    );

    /**
     * 出现在语句里就拒绝的关键字。fail-closed：宁可误拒一个奇怪列名，
     * 也不让写操作、文件、锁、会话变量或管理语句通过。
     */
    private static final Set<String> BLOCKED_KEYWORDS = Set.of(
        "into", "outfile", "dumpfile", "load_file", "for", "lock", "unlock", "share",
        "procedure", "call", "do", "handler", "prepare", "execute", "deallocate",
        "create", "alter", "drop", "truncate", "insert", "update", "delete", "replace",
        "merge", "grant", "revoke", "rename", "analyze", "vacuum", "reindex", "cluster",
        "refresh", "listen", "notify", "discard", "reset", "begin", "commit", "rollback",
        "savepoint", "release", "start", "transaction", "kill", "shutdown", "flush",
        "install", "uninstall", "xa", "purge", "optimize", "repair", "checksum",
        "backup", "restore", "copy", "set", "load", "export", "import", "attach",
        "detach", "pragma", "use"
    );

    private DatabaseSqlGuard() {}

    /** 通过返回 null，不通过返回一句可读的拒绝原因。 */
    public static String rejectReason(String sql) {
        if (sql == null || sql.isBlank()) {
            return "SQL 不能为空";
        }
        String s = sql.strip();
        if (s.length() > MAX_LENGTH) {
            return "SQL 过长（上限 " + MAX_LENGTH + " 字符）";
        }
        // mysql 客户端会把反斜杠解释成自己的元命令（\!、\g 等），
        // 仅靠 shell 引号挡不住；这里直接拒绝，要求改用参数化模板。
        if (s.indexOf('\\') >= 0) {
            return "不允许反斜杠：MySQL 客户端会把它解释成元命令，请改用普通字符串或参数化模板";
        }
        List<Token> tokens;
        try {
            tokens = tokenize(s);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        if (tokens.isEmpty()) {
            return "SQL 不能为空";
        }
        // 只允许末尾一个分号；中间出现分号就是多语句。
        int end = tokens.size();
        if (tokens.get(end - 1).type() == TokenType.SEMICOLON) {
            end--;
        }
        for (int i = 0; i < end; i++) {
            if (tokens.get(i).type() == TokenType.SEMICOLON) {
                return "一次只能执行一条语句";
            }
        }
        if (end == 0) {
            return "SQL 不能为空";
        }
        List<Token> body = tokens.subList(0, end);

        String first = body.get(0).text().toLowerCase(Locale.ROOT);
        if (!ALLOWED_STATEMENTS.contains(first)) {
            return "只允许 SELECT / SHOW / DESC / DESCRIBE 这类只读语句";
        }

        for (int i = 0; i < body.size(); i++) {
            Token t = body.get(i);
            // 双引号在 PostgreSQL 里是「带引号的标识符」，不是字符串。把
            // "pg_sleep"(1) 当普通字符串放过去，等于给函数白名单开了后门。
            // 普通文本里的函数名请用单引号，那才是 STRING，不参与函数判定。
            if (t.type() == TokenType.QUOTED_IDENT) {
                boolean functionCall = i + 1 < body.size()
                    && body.get(i + 1).type() == TokenType.LPAREN;
                if (functionCall) {
                    return "不允许使用带引号的函数调用（无法确认只读）";
                }
                continue;
            }
            if (t.type() != TokenType.IDENT) {
                continue;
            }
            String word = t.text().toLowerCase(Locale.ROOT);
            boolean functionCall = i + 1 < body.size()
                && body.get(i + 1).type() == TokenType.LPAREN;
            if (BLOCKED_KEYWORDS.contains(word)
                && !(functionCall && ALLOWED_FUNCTIONS.contains(word))) {
                return "语句里不允许使用关键字：" + t.text();
            }
            // 函数调用：IDENT 后面紧跟左括号（忽略空白已由 token 化去掉）。
            if (functionCall) {
                boolean qualified = i > 0 && body.get(i - 1).type() == TokenType.DOT;
                if (qualified) {
                    return "不允许使用带库名前缀的函数调用：" + t.text();
                }
                if (NON_FUNCTION_PAREN.contains(word) || ALLOWED_FUNCTIONS.contains(word)) {
                    continue;
                }
                return "无法确认函数 " + t.text() + " 为只读，已拒绝";
            }
        }
        return null;
    }

    public static boolean isReadOnly(String sql) {
        return rejectReason(sql) == null;
    }

    /** 审计用：只记录语句类型，不记录 SQL 原文或其中的敏感常量。 */
    public static String statementKind(String sql) {
        if (sql == null) {
            return "SQL";
        }
        String s = sql.strip().toLowerCase(Locale.ROOT);
        for (String kind : List.of("select", "show", "desc", "describe")) {
            if (s.startsWith(kind)) {
                return kind.toUpperCase(Locale.ROOT);
            }
        }
        return "SQL";
    }

    /**
     * 把已通过校验的 SELECT 包一层 LIMIT 501，把行数上限放到数据库执行端。
     *
     * <p>SHOW / DESC 不能机械套子查询，保持原样；它们的输出仍受 SSH 输出上限约束。
     */
    public static String withRowLimit(String sql, int maxRows) {
        String s = sql.strip();
        if (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        List<Token> tokens = tokenize(s);
        String first = tokens == null || tokens.isEmpty() ? "" : tokens.getFirst().text().toLowerCase(Locale.ROOT);
        if (!"select".equals(first)) {
            return s;
        }
        return "SELECT * FROM (" + s + ") AS opsmind_result LIMIT " + Math.max(1, maxRows + 1);
    }

    /** 库名、表名只允许常规标识符，避免拼进命令时改变结构。 */
    public static boolean validIdentifier(String name) {
        return name != null && name.matches("^[A-Za-z0-9_$]{1,64}$");
    }

    /** 现有库作为客户端连接参数；首字符不能是选项前缀。 */
    public static boolean validSelectedDatabase(String name) {
        return name != null && name.matches("[A-Za-z0-9_$][A-Za-z0-9_$-]{0,63}");
    }

    /** 把字符串包进 shell 单引号，内部单引号按 POSIX 规则转义。 */
    public static String shellQuote(String raw) {
        if (raw == null) {
            return "''";
        }
        return "'" + raw.replace("'", "'\\''") + "'";
    }

    // ------------------------------------------------------------------ 词法

    private enum TokenType { IDENT, QUOTED_IDENT, NUMBER, STRING, PUNCT, LPAREN, RPAREN, DOT, SEMICOLON }

    private record Token(TokenType type, String text) {}

    private static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            // 注释：-- / # / /* */ 一律拒绝，避免用注释隐藏第二条语句或客户端命令。
            if (c == '#' || (c == '-' && i + 1 < s.length() && s.charAt(i + 1) == '-')
                || (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*')) {
                throw new IllegalArgumentException("不允许 SQL 注释");
            }
            if (c == '\'') {
                int start = ++i;
                StringBuilder value = new StringBuilder();
                boolean closed = false;
                while (i < s.length()) {
                    char ch = s.charAt(i);
                    if (ch == c) {
                        if (i + 1 < s.length() && s.charAt(i + 1) == c) {
                            value.append(c);
                            i += 2;
                            continue;
                        }
                        i++;
                        closed = true;
                        break;
                    }
                    value.append(ch);
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("SQL 引号未闭合");
                }
                out.add(new Token(TokenType.STRING, value.toString()));
                continue;
            }
            if (c == '"') {
                // PostgreSQL 的双引号标识符（MySQL 默认是字符串）。按标识符处理，
                // 后面紧跟括号时由校验阶段保守拒绝，避免绕开函数白名单。
                int start = ++i;
                StringBuilder value = new StringBuilder();
                boolean closed = false;
                while (i < s.length()) {
                    char ch = s.charAt(i);
                    if (ch == '"') {
                        if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                            value.append('"');
                            i += 2;
                            continue;
                        }
                        i++;
                        closed = true;
                        break;
                    }
                    value.append(ch);
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("SQL 引号未闭合");
                }
                out.add(new Token(TokenType.QUOTED_IDENT, value.toString()));
                continue;
            }
            if (c == '`') {
                int start = ++i;
                while (i < s.length() && s.charAt(i) != '`') {
                    i++;
                }
                if (i >= s.length()) {
                    throw new IllegalArgumentException("SQL 反引号未闭合");
                }
                String ident = s.substring(start, i);
                i++;
                if (!ident.matches("^[A-Za-z0-9_$]{1,64}$")) {
                    throw new IllegalArgumentException("反引号标识符不合法：" + ident);
                }
                out.add(new Token(TokenType.IDENT, ident));
                continue;
            }
            if (c == '@') {
                throw new IllegalArgumentException("不允许使用会话变量（@）");
            }
            if (c == ':' && i + 1 < s.length() && s.charAt(i + 1) == '=') {
                throw new IllegalArgumentException("不允许使用赋值运算符（:=）");
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < s.length()) {
                    char ch = s.charAt(i);
                    if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '$') {
                        i++;
                    } else {
                        break;
                    }
                }
                out.add(new Token(TokenType.IDENT, s.substring(start, i)));
                continue;
            }
            if (Character.isDigit(c)) {
                int start = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) {
                    i++;
                }
                out.add(new Token(TokenType.NUMBER, s.substring(start, i)));
                continue;
            }
            switch (c) {
                case '(' -> out.add(new Token(TokenType.LPAREN, "("));
                case ')' -> out.add(new Token(TokenType.RPAREN, ")"));
                case '.' -> out.add(new Token(TokenType.DOT, "."));
                case ';' -> out.add(new Token(TokenType.SEMICOLON, ";"));
                default -> out.add(new Token(TokenType.PUNCT, String.valueOf(c)));
            }
            i++;
        }
        return out;
    }
}
