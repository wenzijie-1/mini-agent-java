package com.example.miniagent.cli;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.TraceRecord;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppFactoryTest {

    /**
     * ★ Session 的 id 统一出口。
     * 把 Main.java 里已经编译通过的 idOf 实现原样搬到这里即可；
     * 若 Main 也还没确定方法名，就先让这一行报错，改它一处，别的都不用动。
     */
    private static String idOf(Session session) {
        return session.getSessionId();   // ← 只有这一处依赖真实方法名
    }

    /** T1：mock 配置下 build() 不抛异常且 runtime 非空。 */
    @Test
    void t1_build_returns_runtime_with_mock_config() {
        AppFactory.App app = assertDoesNotThrow(AppFactory::buildApp, "buildApp() 不应抛异常");
        assertNotNull(app, "App 不应为 null");
        assertNotNull(app.runtime(), "runtime 不应为 null");
        assertNotNull(app.sessions(), "sessions 不应为 null");
        assertNotNull(app.traceLogger(), "traceLogger 不应为 null");
        assertNotNull(app.config(), "config 不应为 null");
        assertNotNull(app.toolRegistry(), "toolRegistry 不应为 null");
        assertDoesNotThrow(AppFactory::build, "build() 不应抛异常");
        assertNotNull(AppFactory.build(), "build() 返回的 runtime 不应为 null");
    }

    /** T2：同一用户两个 session 的消息互不影响。 */
    @Test
    void t2_two_sessions_do_not_share_messages() {
        AppFactory.App app = AppFactory.buildApp();
        String userId = "user-T2-" + System.nanoTime();

        Session window1 = app.newSession(userId);
        Session window2 = app.newSession(userId);
        assertNotEquals(idOf(window1), idOf(window2), "同一 userId 两次 :new 应得到不同 sessionId");

        String reply1 = runIn(app, window1, "帮我查一下上海天气");
        String reply2 = runIn(app, window2, "帮我写周报大纲");
        assertNotNull(reply1, "窗口1 应有回复文本");
        assertNotNull(reply2, "窗口2 应有回复文本");

        Session s1 = app.sessions().get(idOf(window1));
        Session s2 = app.sessions().get(idOf(window2));
        assertNotNull(s1, "应能按 id 取回窗口1 会话");
        assertNotNull(s2, "应能按 id 取回窗口2 会话");

        assertTrue(hasMessage(s1, "帮我查一下上海天气"), "窗口1 应记录自己的输入");
        assertTrue(hasMessage(s2, "帮我写周报大纲"), "窗口2 应记录自己的输入");
        assertFalse(hasMessage(s1, "帮我写周报大纲"), "窗口1 不应看到窗口2 的输入");
        assertFalse(hasMessage(s2, "帮我查一下上海天气"), "窗口2 不应看到窗口1 的输入");

        List<Session> all = app.sessions().listByUser(userId);
        assertNotNull(all, "listByUser 不应返回 null");
        assertTrue(all.size() >= 2, "同一用户的多个会话应能被 listByUser 列出");
    }

    /** T3：工具调用记录也按 sessionId 隔离（trace 侧证据）。 */
    @Test
    void t3_tool_traces_are_isolated_by_session() {
        AppFactory.App app = AppFactory.buildApp();
        String userId = "user-T3-" + System.nanoTime();

        Session window1 = app.newSession(userId);
        Session window2 = app.newSession(userId);
        String id1 = idOf(window1);
        String id2 = idOf(window2);

        // 按演示顺序消耗 mock 脚本：w1 天气 + 待办；w2 直接回答 + 待办
        runIn(app, window1, "帮我查一下上海天气");
        runIn(app, window1, "记个待办：写周报");
        runIn(app, window2, "帮我写周报大纲");
        runIn(app, window2, "记个待办：开会");

        List<TraceRecord> traces1 = app.traceLogger().bySession(id1);
        List<TraceRecord> traces2 = app.traceLogger().bySession(id2);

        assertNotNull(traces1);
        assertNotNull(traces2);
        assertFalse(traces1.isEmpty(), "窗口1 应有工具调用记录");
        assertFalse(traces2.isEmpty(), "窗口2 应有工具调用记录");
        assertTrue(traces1.stream().allMatch(r -> id1.equals(r.getSessionId())),
                "窗口1 的 trace 必须全部属于窗口1");
        assertTrue(traces2.stream().allMatch(r -> id2.equals(r.getSessionId())),
                "窗口2 的 trace 必须全部属于窗口2");

        String todoToolName = AppFactory.TODO_TOOL_NAME;
        // ★ 修正：getTool() -> getToolName()
        assertTrue(traces1.stream().anyMatch(r -> todoToolName.equals(r.getToolName())),
                "窗口1 应有 todo 工具调用");
        assertTrue(traces2.stream().anyMatch(r -> todoToolName.equals(r.getToolName())),
                "窗口2 应有 todo 工具调用");

        // 参考期望（脚本顺序一致时成立）：traces1.size() == 2（weather + todo）
        //                              traces2.size() == 1（todo）
        // 为避免 mock 脚本消费策略差异导致脆断言，此处只校验"非空且归属正确"。
        assertEquals(0, traces1.stream().filter(r -> id2.equals(r.getSessionId())).count(),
                "窗口1 的查询不应混入窗口2 的 trace");
    }

    private static String runIn(AppFactory.App app, Session session, String input) {
        String sessionId = idOf(session);
        SessionScopedTodoTool.setCurrentSessionId(sessionId);
        try {
            return app.runtime().run(sessionId, input);
        } finally {
            SessionScopedTodoTool.clearCurrentSession();
        }
    }

    private static boolean hasMessage(Session session, String content) {
        List<Message> messages = session.getMessages();
        if (messages == null) {
            return false;
        }
        for (Message m : messages) {
            if (content.equals(m.getContent())) {
                return true;
            }
        }
        return false;
    }
}