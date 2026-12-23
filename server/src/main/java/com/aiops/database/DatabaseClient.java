package com.aiops.database;

import com.aiops.common.BizException;
import java.nio.charset.StandardCharsets;

/** SSH 标准输入首行存放客户端凭据，后续内容留给数据库客户端。 */
final class DatabaseClient {
    private DatabaseClient() {}

    private static final String TEMP = """
        umask 077
        f=$(mktemp /tmp/zops-db.XXXXXXXXXX) || exit 1
        trap 'rm -f -- "$f"' EXIT
        trap 'exit 1' HUP INT TERM
        unset zops_password
        IFS= read -r zops_password || exit 1
        """;
    static final String MYSQL = TEMP + """
        printf '[client]\\n%s\\n' "$zops_password" > "$f" || exit 1
        unset zops_password
        mysql --defaults-file="$f"\s""";
    static final String POSTGRES = TEMP + """
        printf '%s\\n' "$zops_password" > "$f" || exit 1
        unset zops_password
        PGPASSFILE="$f"\s""";

    static byte[] input(DbInstance db, String password, String sql) {
        if (password.indexOf('\0') >= 0) throw new BizException(400, "数据库口令不能包含空字符");
        if (DbInstance.ENGINE_REDIS.equals(db.getEngine())) return password.getBytes(StandardCharsets.UTF_8);
        String line;
        if (DbInstance.ENGINE_POSTGRES.equals(db.getEngine())) {
            line = "127.0.0.1:" + db.getPort() + ":*:" + pgField(db.getDbUser()) + ":" + pgField(password);
        } else {
            line = "password=\"" + password.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
        }
        return (line + "\n" + (sql == null ? "" : sql + "\n")).getBytes(StandardCharsets.UTF_8);
    }

    private static String pgField(String value) {
        if (value.contains("\n") || value.contains("\r"))
            throw new BizException(400, "PostgreSQL 凭据不能包含换行");
        return value.replace("\\", "\\\\").replace(":", "\\:");
    }
}
