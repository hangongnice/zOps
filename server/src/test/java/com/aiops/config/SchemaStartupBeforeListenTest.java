package com.aiops.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.server.servlet.context.ServletWebServerInitializedEvent;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

/** 数据库不可校验时，不能先开放端口再失败。 */
class SchemaStartupBeforeListenTest {
    @Test
    @Timeout(20)
    void slowSchemaCheckDoesNotOpenHttpPort() throws Exception {
        int port;
        try (ServerSocket reserve = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = reserve.getLocalPort();
        }
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new SQLException("测试等待超时");
            throw new SQLException("模拟数据库不可用");
        });
        var context = new AnnotationConfigServletWebServerApplicationContext();
        var serverFactory = new TomcatServletWebServerFactory(port);
        serverFactory.setAddress(InetAddress.getByName("127.0.0.1"));
        context.registerBean(TomcatServletWebServerFactory.class, () -> serverFactory);
        context.registerBean(DataSource.class, () -> dataSource);
        context.registerBean(SchemaStartupCheck.class);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var startup = executor.submit(context::refresh);
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS), "结构检查必须开始执行");
                try (Socket probe = new Socket()) {
                    assertThrows(IOException.class, () -> probe.connect(new InetSocketAddress("127.0.0.1", port), 300),
                        "结构检查未完成时不能接受 HTTP 连接");
                }
            } finally {
                release.countDown();
            }
            assertThrows(ExecutionException.class, () -> startup.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            context.close();
        }
    }

    @Test
    void failedSchemaCheckStopsBeforeWebServerStarts() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("模拟数据库不可用"));
        assertStopsBeforeListen(dataSource);
    }

    @Test
    void missingSchemaStopsBeforeWebServerStarts() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        ResultSet empty = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(connection.getCatalog()).thenReturn("aiops");
        when(metadata.getURL()).thenReturn("jdbc:mysql://isolated/aiops");
        when(metadata.getTables(any(), any(), any(), any())).thenReturn(empty);
        when(metadata.getColumns(any(), any(), any(), any())).thenReturn(empty);
        assertStopsBeforeListen(dataSource);
    }

    private void assertStopsBeforeListen(DataSource dataSource) {
        AtomicBoolean started = new AtomicBoolean();
        var context = new AnnotationConfigServletWebServerApplicationContext();
        context.registerBean(TomcatServletWebServerFactory.class, () -> new TomcatServletWebServerFactory(0));
        context.registerBean(DataSource.class, () -> dataSource);
        context.registerBean(SchemaStartupCheck.class);
        context.addApplicationListener(event -> {
            if (event instanceof ServletWebServerInitializedEvent) started.set(true);
        });
        try {
            assertThrows(RuntimeException.class, context::refresh);
            assertFalse(started.get(), "数据库检查失败时不能先启动 Web 服务");
        } finally {
            context.close();
        }
    }
}
