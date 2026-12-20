package com.aiops.agent;

import com.aiops.config.AppProperties;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.SyncTaskExecutor;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 排查已经结束、断线的前端重连回来时，必须仍能补发到「本轮已结束」。
 *
 * <p>任务收尾会清空事件历史以释放内存；若断线期间排查恰好结束，重连后补发的
 * 历史为空，客户端收不到结束信号，界面会一直停留在处理中。
 */
@ExtendWith(MockitoExtension.class)
class StreamReplayAfterFinishTest {

    private static final Long SESSION_ID = 7L;

    @Mock AgentLoop loop;
    @Mock AgentSessionService sessions;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock com.aiops.host.HostService hostService;

    private AgentController controller;

    @BeforeEach
    void setUp() {
        AppProperties.Agent props = new AppProperties.Agent();
        AgentStreamService streams = new AgentStreamService(props);
        AgentRunService runs = new AgentRunService(loop, sessions, new SyncTaskExecutor(), props,
            userRepo, hostService, null, null, null, streams);
        controller = new AgentController(sessions, userRepo,
            new com.aiops.security.AuthInterceptor(null, null), null, null, null, runs, streams);
    }

    // ---------- 反射工具（Stream 是私有内部类，只能这么碰） ----------

    private static Method method(String name, Class<?>... params) throws Exception {
        Method m = AgentStreamService.class.getDeclaredMethod(name, params);
        m.setAccessible(true);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Object> streamsOf(AgentController c) throws Exception {
        Field f = AgentStreamService.class.getDeclaredField("streams");
        f.setAccessible(true);
        return (Map<Long, Object>) f.get(c.streamService());
    }

    private static Object newStream() throws Exception {
        var ctor = Class.forName("com.aiops.agent.AgentStreamService$Stream")
            .getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private Object streamFor(Long id) throws Exception {
        return streamsOf(controller).computeIfAbsent(id, k -> {
            try {
                return newStream();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static Field field(Object stream, String name) throws Exception {
        Field f = stream.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static List<AgentEvent> historyOf(Object stream) throws Exception {
        SseEventLog log = (SseEventLog) field(stream, "log").get(stream);
        List<AgentEvent> events = new java.util.ArrayList<>();
        for (SseEventLog.Entry entry : log.snapshot()) {
            events.add(entry.event());
        }
        return events;
    }

    /** 读出该 Stream 留存的终止信号（没留则为 null） */
    private static AgentEvent terminalOf(Object stream) throws Exception {
        SseEventLog log = (SseEventLog) field(stream, "log").get(stream);
        SseEventLog.Entry terminal = log.lastTerminal();
        return terminal == null ? null : terminal.event();
    }

    /** 受理一次任务（bumpGeneration），模拟 runLoop 开始的入口动作 */
    private long bumpGeneration(Long sessionId) throws Exception {
        return (long) method("bumpGeneration", Long.class).invoke(controller.streamService(), sessionId);
    }

    private void publish(Object stream, AgentEvent e) throws Exception {
        method("publish", Long.class, AgentEvent.class).invoke(controller.streamService(), SESSION_ID, e);
        assertTrue(historyOf(stream).contains(e));
    }

    private void releaseHistory(long gen) throws Exception {
        method("releaseHistory", Long.class, long.class).invoke(controller.streamService(), SESSION_ID, gen);
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("任务收尾清空历史后，结束信号仍留着给重连的客户端")
    void finishedRunStillKeepsTerminalEventForReconnect() throws Exception {
        Object stream = streamFor(SESSION_ID);
        long gen = bumpGeneration(SESSION_ID);

        publish(stream, new AgentEvent.AssistantText("磁盘已用 98%"));
        publish(stream, new AgentEvent.Final("磁盘已用 98%", 1, 1200, null));

        releaseHistory(gen);

        assertEquals(0, historyOf(stream).size(),
            "事件历史应当清空（那正是清理它省内存的目的）");

        // 关键：清空之后，重连的客户端还是得知道「这一轮已经结束了」
        AgentEvent terminal = terminalOf(stream);
        assertNotNull(terminal,
            "结束信号被一起清掉了 —— 断线重连的前端会永远卡在「正在思考」，"
                + "这正是用户实测到的现象");

        assertTrue(terminal instanceof AgentEvent.Final);
        assertEquals("磁盘已用 98%", ((AgentEvent.Final) terminal).getText());
    }

    @Test
    @DisplayName("排查失败也要留结束信号")
    void failedRunAlsoKeepsTerminalEvent() throws Exception {
        Object stream = streamFor(SESSION_ID);
        long gen = bumpGeneration(SESSION_ID);

        publish(stream, new AgentEvent.Failed("模型调用失败"));
        releaseHistory(gen);

        AgentEvent terminal = terminalOf(stream);
        assertNotNull(terminal, "失败也是终止信号，重连的客户端同样要靠它停下来");
        assertTrue(terminal instanceof AgentEvent.Failed);
    }

    @Test
    @DisplayName("排查还在跑时不该有结束信号（否则会误报完成）")
    void runningRunHasNoTerminalEvent() throws Exception {
        Object stream = streamFor(SESSION_ID);
        bumpGeneration(SESSION_ID);

        publish(stream, new AgentEvent.AssistantText("正在看日志"));

        assertNull(terminalOf(stream));
    }

    @Test
    @DisplayName("新一轮排查开始时，上一轮的结束信号要清掉")
    void newRunClearsPreviousTerminalEvent() throws Exception {
        Object stream = streamFor(SESSION_ID);
        long firstGen = bumpGeneration(SESSION_ID);
        publish(stream, new AgentEvent.Final("上一轮的结论", 1, 100, null));
        releaseHistory(firstGen);
        assertNotNull(terminalOf(stream));

        // 用户又问了一句
        bumpGeneration(SESSION_ID);

        assertNull(terminalOf(stream),
            "新一轮开始后，上一轮的结束信号必须清掉，"
                + "否则这轮刚建流就被告知「已结束」，界面直接不转圈");
    }
}
