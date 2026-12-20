package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PanelPlannerTest {

    private final PanelPlanner planner = new PanelPlanner(new AgentRoleRegistry());

    private java.util.List<String> keys(String question, TaskMode mode) {
        return planner.plan(question, mode).roleKeys();
    }

    @Test
    void connectionProblemBringsNetworkAndDatabase() {
        var k = keys("MySQL 连不上了", TaskMode.DIAGNOSE);
        assertTrue(k.contains("network"), "连不上应派网络专家：" + k);
        assertTrue(k.contains("database"), "提到 MySQL 应派数据库专家：" + k);
    }

    @Test
    void diskProblemBringsSystem() {
        var k = keys("磁盘好像满了", TaskMode.DIAGNOSE);
        assertTrue(k.contains("system"));
    }

    @Test
    void atLeastTwoRoles() {
        var k = keys("磁盘满了", TaskMode.DIAGNOSE);
        assertTrue(k.size() >= 2, "专家团至少两个方向：" + k);
    }

    @Test
    void atMostFourRoles() {
        var k = keys("网络不通、磁盘满、mysql 慢、服务挂了、还被入侵了", TaskMode.DIAGNOSE);
        assertTrue(k.size() <= 4, "最多四个专家：" + k);
    }

    @Test
    void deployAlwaysHasThreeAngles() {
        var k = keys("帮我部署 MySQL", TaskMode.DEPLOY);
        assertEquals(4, k.size());
        assertTrue(k.contains("deploy-database"));
        assertTrue(k.contains("architect"));
        assertTrue(k.contains("deploy-security"));
        assertTrue(k.contains("deploy-ops"));
    }

    @Test
    void deployKeywordReordersButKeepsAll() {
        var k = keys("公网暴露的部署，要注意密码安全", TaskMode.DEPLOY);
        assertEquals(3, k.size());
        assertEquals("deploy-security", k.get(0), "明确提到安全时应排在前面");
    }

    @Test
    void emptyQuestionFallsBackToDefaults() {
        var k = keys("", TaskMode.DIAGNOSE);
        assertTrue(k.contains("network"));
        assertTrue(k.contains("system"));
    }

    @Test
    void planHasReason() {
        var plan = planner.plan("mysql 连不上", TaskMode.DIAGNOSE);
        assertTrue(plan.reason().contains("派出"));
    }

    @Test
    void preferredExpertIsHonoured() {
        var k = planner.plan("随便部署点东西", TaskMode.DEPLOY,
            java.util.List.of("deploy-fullstack")).roleKeys();
        assertEquals(java.util.List.of("deploy-fullstack"), k,
            "用户点名召唤的专家必须上场：" + k);
    }

    @Test
    void preferredExpertOfOtherModeFallsBack() {
        var k = planner.plan("磁盘满了", TaskMode.DIAGNOSE,
            java.util.List.of("deploy-fullstack")).roleKeys();
        assertTrue(!k.contains("deploy-fullstack"), "部署专家不能混进排查会诊：" + k);
        assertTrue(k.size() >= 2, "点名无效时应回退到默认点将：" + k);
    }

    @Test
    void preferredExpertListIsCapped() {
        var k = planner.plan("部署", TaskMode.DEPLOY, java.util.List.of(
            "architect", "deploy-security", "deploy-ops", "deploy-container",
            "deploy-fullstack", "deploy-frontend")).roleKeys();
        assertTrue(k.size() <= 4, "最多四个专家：" + k);
    }

    @Test
    void embyContainerBringsContainerExpert() {
        var k = keys("部署最新版本 emby 容器", TaskMode.DEPLOY);
        assertTrue(k.contains("deploy-container"), "提到容器/emby 应派容器交付专家：" + k);
    }

    @Test
    void specificDiagnoseDirectionsComeBeforeGenericSymptoms() {
        assertEquals("k8s-workload", keys("K8s 应用反复重启", TaskMode.DIAGNOSE).getFirst());
        assertEquals("k8s-service", keys("EndpointSlice 没有就绪端点", TaskMode.DIAGNOSE).getFirst());
        assertEquals("k8s-node", keys("K3s 工作节点无法加入", TaskMode.DIAGNOSE).getFirst());
        assertEquals("container", keys("Docker 容器服务启动失败、网络不通", TaskMode.DIAGNOSE).getFirst());
        assertEquals("fullstack", keys("前后端跨域，接口联调异常", TaskMode.DIAGNOSE).getFirst());
        assertEquals("code-review", keys("代码评审：异常堆栈与依赖冲突", TaskMode.DIAGNOSE).getFirst());
    }

    @Test
    void generalEngineeringDirectionsAreDiscoverable() {
        assertTrue(keys("React 前端页面交互异常", TaskMode.DIAGNOSE).contains("frontend"));
        assertTrue(keys("Spring 后端服务逻辑异常", TaskMode.DIAGNOSE).contains("backend"));
        assertTrue(keys("部署 FastAPI 后端服务", TaskMode.DEPLOY).contains("deploy-backend"));
    }
}
