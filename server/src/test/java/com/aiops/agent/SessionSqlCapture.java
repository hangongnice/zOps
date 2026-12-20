package com.aiops.agent;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.hibernate.resource.jdbc.spi.StatementInspector;

public class SessionSqlCapture implements StatementInspector {
    static final Queue<String> SQL = new ConcurrentLinkedQueue<>();
    @Override public String inspect(String sql) { SQL.add(sql); return sql; }
}
