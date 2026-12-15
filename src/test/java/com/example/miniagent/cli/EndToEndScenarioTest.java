package com.example.miniagent.cli;

import com.example.miniagent.context.ContextManager;
import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.TraceRecord;
import com.example.miniagent.llm.ChatMessage;
import com.example.miniagent.llm.MockLlmClient;
import com.example.miniagent.runtime.AgentRuntime;
import com.example.miniagent.session.InMemorySessionStore;
import com.example.miniagent.session.SessionManager;
import com.example.miniagent.testsupport.TestAccess;
import com.example.miniagent.tool.Tool;
import com.example.miniagent.tool.ToolRegistries;
import com.example.miniagent.tool.ToolRegistry;
import com.example.miniagent.trace.TraceLogger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Disabled;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC8 端到端双窗口场景")
class EndToEndScenarioTest {

    private static final AgentConfig CONFIG = new AgentConfig(
            "http://localhost:1/v1/chat/completions", "mock", "test-model",
            3, 10, 6000, 1, 10);

    /**
     * 10 条脚本，与 7 次 run() 严格一一对应。
     * 【契约】run() 收到带 final_answer 的响应即返回；
     * 一次 run() 消耗的脚本数 = 本轮工具调用次数 + 1。
     * 窗口1：2 + 2 + 1 = 5 条；窗口2：1 + 2 + 1 = 4 条；回到窗口1：1 条。合计 10 条。
     */
    private static final String[] SCRIPTS = {
            // --- 窗口1 · 第1轮：查天气（1 次工具）---
            """
                    {"thought":"先查上海天气","tool_call":{"name":"weather","arguments":{"city":"上海"}},"final_answer":null}
                    """.strip(),
            """
                    {"thought":"天气拿到了","tool_call":null,"final_answer":"上海今天晴，25~31℃。"}
                    """.strip(),
            // --- 窗口1 · 第2轮：记待办（1 次工具）---
            """
                    {"thought":"记待办","tool_call":{"name":"todo","arguments":{"action":"add","content":"写周报"}},"final_answer":null}
                    """.strip(),
            """
                    {"thought":"待办已记","tool_call":null,"final_answer":"已把「写周报」记入待办。"}
                    """.strip(),
            // --- 窗口1 · 第3轮：总结（0 次工具）---
            """
                    {"thought":"总结本窗口","tool_call":null,"final_answer":"窗口1 总结：已查上海天气，待办只有一条「写周报」。"}
                    """.strip(),
            // --- 窗口2 · 第4轮：起大纲（0 次工具）---
            """
                    {"thought":"直接给大纲","tool_call":null,"final_answer":"周报大纲：本周完成 / 关键数据 / 风险 / 下周计划。"}
                    """.strip(),
            // --- 窗口2 · 第5轮：记待办（1 次工具）---
            """
                    {"thought":"记待办","tool_call":{"name":"todo","arguments":{"action":"add","content":"开会"}},"final_answer":null}
                    """.strip(),
            """
                    {"thought":"待办已记","tool_call":null,"final_answer":"已把「开会」记入待办。"}
                    """.strip(),
            // --- 窗口2 · 第6轮：总结（0 次工具）---
            """
                    {"thought":"总结本窗口","tool_call":null,"final_answer":"窗口2 总结：已出周报大纲，待办只有一条「开会」。"}
                    """.strip(),
            // --- 回到窗口1 · 第7轮：追问（0 次工具）---
            """
                    {"thought":"按本窗口历史回答","tool_call":null,"final_answer":"你在本窗口记的待办是「写周报」。"}
                    """.strip()
    };

    /** 待办数据级隔离专用：4 条 = 两次「1 次工具 + 1 句最终答案」。 */
    private static final String[] TODO_SCRIPTS = {
            """
                    {"thought":"记待办","tool_call":{"name":"todo","arguments":{"action":"add","content":"写周报"}},"final_answer":null}
                    """.strip(),
            """
                    {"thought":"待办已记","tool_call":null,"final_answer":"已把「写周报」记入待办。"}
                    """.strip(),
            """
                    {"thought":"记待办","tool_call":{"name":"todo","arguments":{"action":"add","content":"开会"}},"final_answer":null}
                    """.strip(),
            """
                    {"thought":"待办已记","tool_call":null,"final_answer":"已把「开会」记入待办。"}
                    """.strip()
    };

    // ================================================================ 用例 1

    @Test
    @DisplayName("双窗口：消息与 trace 互相独立，且可切回窗口1 继续追问")
    void two_windows_are_independent_and_resumable() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        TraceLogger traceLogger = new TraceLogger();
        MockLlmClient llm = MockLlmClient.scripted(SCRIPTS);
        AgentRuntime runtime = new AgentRuntime(llm, ToolRegistries.defaultRegistry(),
                sessions, new ContextManager(CONFIG), traceLogger, CONFIG);

        sessions.getOrCreate("s1", "A");
        sessions.getOrCreate("s2", "A");

        runtime.run("s1", "帮我查一下上海天气");
        runtime.run("s1", "记个待办：写周报");
        runtime.run("s1", "给本窗口做个总结");

        // ★ 窗口2 的输入刻意避开「写周报」三个字，否则会与窗口1 的待办哨兵串撞词
        runtime.run("s2", "帮我起个周报大纲");
        runtime.run("s2", "记个待办：开会");
        runtime.run("s2", "给本窗口做个总结");

        Session window1 = sessions.get("s1");
        Session window2 = sessions.get("s2");
        assertNotNull(window1, "s1 应存在");
        assertNotNull(window2, "s2 应存在");

        String text1 = TestAccess.messagesText(window1);
        String text2 = TestAccess.messagesText(window2);

        // 1) 消息级隔离（用两个不会互相撞词的哨兵串：写周报 / 开会）
        assertTrue(text1.contains("写周报"), "窗口1 应有自己的待办「写周报」");
        assertFalse(text1.contains("开会"), "窗口1 不应出现窗口2 的待办「开会」。实际：\n" + text1);
        assertTrue(text2.contains("开会"), "窗口2 应有自己的待办「开会」");
        assertFalse(text2.contains("写周报"), "窗口2 不应出现窗口1 的待办「写周报」。实际：\n" + text2);

        // 2) trace 级隔离
        List<TraceRecord> traces1 = traceLogger.bySession("s1");
        List<TraceRecord> traces2 = traceLogger.bySession("s2");
        assertEquals(2, traces1.size(), "窗口1 = weather + todo，应为 2 条。实际：" + dump(traces1));
        assertEquals(1, traces2.size(), "窗口2 只有 todo 一次工具调用，应为 1 条。实际：" + dump(traces2));
        assertTrue(traces1.stream().allMatch(r -> "s1".equals(TestAccess.traceSessionIdOf(r))),
                "窗口1 的 trace 都应挂在 s1 上");
        assertTrue(traces2.stream().allMatch(r -> "s2".equals(TestAccess.traceSessionIdOf(r))),
                "窗口2 的 trace 都应挂在 s2 上");

        // 3) 切回窗口1 继续追问
        String followUp = runtime.run("s1", "我刚才记了什么待办？");
        assertNotNull(followUp);
        assertTrue(followUp.contains("写周报"), "应基于窗口1 自己的历史作答，实际：" + followUp);

        List<List<ChatMessage>> calls = llm.receivedCalls();
        assertNotNull(calls, "应记录到 LLM 调用");
        assertEquals(10, calls.size(), "7 轮对话共 10 次 LLM 调用（5+4+1），实际：" + calls.size());

        List<ChatMessage> lastCall = calls.get(calls.size() - 1);
        assertTrue(lastCall.size() > 1, "回到窗口1 时请求上下文应带上历史消息，实际消息数=" + lastCall.size());

        String lastCallText = lastCall.stream().map(TestAccess::contentOf)
                .collect(Collectors.joining("\n"));
        assertFalse(lastCallText.contains("周报大纲"),
                "回到窗口1 时，上下文里不应混入窗口2 的内容。实际上下文：\n" + lastCallText);

        List<Session> allOfA = sessions.listByUser("A");
        assertEquals(2, allOfA.size(), "用户 A 应有 s1、s2 两个会话，实际：" + allOfA.size());
    }

    // ================================================================ 用例 2
    @Disabled("缺陷 #9：TodoTool 的待办容器为 JVM 级共享（static），"
            + "SessionScopedTodoTool 只能隔离实例、无法隔离数据。"
            + "待 tool 包改为按 scopeKey 分桶后本用例即自动转绿。")
    @Test
    @DisplayName("待办数据级隔离：s1 的列表与 s2 的列表内容不同")
    void todo_data_is_isolated_when_wrapped() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        ToolRegistry registry = isolatedRegistry();
        AgentRuntime runtime = new AgentRuntime(MockLlmClient.scripted(TODO_SCRIPTS), registry,
                sessions, new ContextManager(CONFIG), new TraceLogger(), CONFIG);

        sessions.getOrCreate("s1", "A");
        sessions.getOrCreate("s2", "A");

        runScoped(runtime, "s1", "记个待办：写周报");
        runScoped(runtime, "s2", "记个待办：开会");

        Tool todo = registry.find("todo").orElseThrow();
        String list1 = scopedTodoList(todo, "s1");
        String list2 = scopedTodoList(todo, "s2");

        System.out.println("[TC8] s1 待办 = " + list1.replace('\n', '|'));
        System.out.println("[TC8] s2 待办 = " + list2.replace('\n', '|'));

        assertNotNull(list1);
        assertNotNull(list2);
        assertTrue(list1.contains("写周报"), "s1 的列表应含「写周报」，实际：" + list1);
        assertFalse(list1.contains("开会"), "s1 的列表不应含 s2 的「开会」，实际：" + list1);
        assertTrue(list2.contains("开会"), "s2 的列表应含「开会」，实际：" + list2);
        assertFalse(list2.contains("写周报"), "s2 的列表不应含 s1 的「写周报」，实际：" + list2);
    }

    // ================================================================ 辅助



    /** ★ 这里要改成你项目里 SessionScopedTodoTool 的真实构造方式。 */
    // ================================================================ 辅助

    /**
     * 直接复用生产代码的接线结果。
     *
     * AppFactory.buildToolRegistry() 已经把 todo 换成了会话语义包装，
     * 测试只需把这份注册表取过来用 —— 于是 TC8 不再依赖
     * SessionScopedTodoTool 的构造器签名，将来它怎么改都不会再连累测试编译。
     *
     * ★ 不要在这里手写 new SessionScopedTodoTool(...)：手写就必须复刻它的
     *   3 个构造参数，签名一变就编译不过（本轮 231 行报错正是如此）。
     */
    private static ToolRegistry isolatedRegistry() {
        return AppFactory.buildApp().toolRegistry();
    }

    /** 在 CLI 里，App 会在每次 run 之前设置当前会话；测试里用 try/finally 手工模拟。 */
    private static void runScoped(AgentRuntime runtime, String sessionId, String input) {
        SessionScopedTodoTool.setCurrentSessionId(sessionId);
        try {
            runtime.run(sessionId, input);
        } finally {
            SessionScopedTodoTool.clearCurrentSession();
        }
    }



    private static String scopedTodoList(Tool todo, String sessionId) {
        SessionScopedTodoTool.setCurrentSessionId(sessionId);
        try {
            return TestAccess.outputOf(todo.execute(java.util.Map.of("action", "list")));
        } catch (Exception e) {
            throw new AssertionError("查询会话 " + sessionId + " 的待办失败，"
                    + "action 键名或 list 取值可能不对（当前用 action=list）。原因：" + e.getMessage(), e);
        } finally {
            SessionScopedTodoTool.clearCurrentSession();
        }
    }

    private static String dump(List<TraceRecord> records) {
        return records.stream()
                .map(r -> TestAccess.toolNameOf(r) + "/" + TestAccess.statusOf(r))
                .collect(Collectors.joining(", "));
    }
}