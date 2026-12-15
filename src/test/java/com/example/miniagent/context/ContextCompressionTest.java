package com.example.miniagent.context;

import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Session;
import com.example.miniagent.llm.ChatMessage;
import com.example.miniagent.llm.MockLlmClient;
import com.example.miniagent.runtime.AgentRuntime;
import com.example.miniagent.session.InMemorySessionStore;
import com.example.miniagent.session.SessionManager;
import com.example.miniagent.testsupport.TestAccess;
import com.example.miniagent.tool.ToolRegistry;
import com.example.miniagent.tool.ToolRegistries;
import com.example.miniagent.trace.TraceLogger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC6 上下文管理与压缩")
class ContextCompressionTest {

    /**
     * ★ 参数顺序按 AgentConfig 字段声明顺序：
     * baseUrl, apiKey, model, maxLoopTurns, maxContextTurns, maxContextChars, retryCount, timeoutSeconds
     * 若编译报参数类型不匹配，按 IDEA 的参数提示调整这里即可（全项目仅此一处）。
     * maxContextTurns=6 / maxContextChars=600 是特意设小，便于稳定触发压缩。
     */
    private static final AgentConfig CONFIG = new AgentConfig(
            "http://localhost:1/v1/chat/completions",
            "mock",
            "test-model",
            3,
            6,
            600,
            1,
            10);

    private static final String SCRIPT_CALC_CALL = """
            {"thought":"需要计算","tool_call":{"name":"calculator","arguments":{"expression":"(12+8)*3"}},"final_answer":null}
            """.strip();

    private static final String SCRIPT_CALC_FINAL = """
            {"thought":"拿到计算结果","tool_call":null,"final_answer":"计算结果是 60"}
            """.strip();

    @Test
    @DisplayName("30 条消息触发压缩后数量下降且 contextSummary 非空")
    void compression_shrinks_messages_and_fills_summary() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        Session session = sessions.getOrCreate("s-ctx", "A");
        for (int i = 0; i < 30; i++) {
            sessions.appendMessage("s-ctx", Message.userInput("用户第 " + i + " 轮提问内容"));
        }

        int before = session.getMessages().size();
        new ContextCompressor(CONFIG).compressIfNeeded(session);
        int after = session.getMessages().size();

        assertTrue(after < before, "压缩后消息数应下降，前=" + before + " 后=" + after);
        assertNotNull(session.getContextSummary(), "contextSummary 不应为 null");
        assertFalse(session.getContextSummary().isBlank(), "contextSummary 不应为空");
    }

    @Test
    @DisplayName("build() 返回列表首元素 role == system")
    void build_starts_with_system_message() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        Session session = sessions.getOrCreate("s-ctx", "A");
        sessions.appendMessage("s-ctx", Message.userInput("你好"));

        List<ChatMessage> built = new ContextManager(CONFIG).build(session, "你是最小 Agent 的助手");
        assertNotNull(built, "build() 不应返回 null");
        assertFalse(built.isEmpty(), "build() 不应返回空列表");
        assertEquals("system", TestAccess.roleOf(built.get(0)),
                "首元素 role 应为 system，实际：" + TestAccess.roleOf(built.get(0)));
    }

    @Test
    @DisplayName("TOOL_CALL 与紧随的 TOOL_RESULT 要么都在要么都不在")
    void tool_call_and_result_stay_paired() {
        RuntimeHandle handle = newRuntime(SCRIPT_CALC_CALL, SCRIPT_CALC_FINAL);
        handle.run("s-pair", "帮我算 (12+8)*3");

        // 再灌入大量消息，把工具配对挤出上下文窗口
        for (int i = 0; i < 30; i++) {
            handle.sessions().appendMessage("s-pair", Message.userInput("追问 " + i + "：再讲讲"));
        }

        Session session = handle.sessions().get("s-pair");
        new ContextCompressor(CONFIG).compressIfNeeded(session);

        long calls = session.getMessages().stream()
                .filter(m -> MessageType.TOOL_CALL.equals(m.getType())).count();
        long results = session.getMessages().stream()
                .filter(m -> MessageType.TOOL_RESULT.equals(m.getType())).count();

        assertEquals(calls, results,
                "TOOL_CALL(" + calls + ") 与 TOOL_RESULT(" + results + ") 应成对出现，不能有孤儿消息");
    }

    @Test
    @DisplayName("压缩后仍能取到最近一次工具调用及其结果（带工具追问）")
    void recent_tool_result_survives_compression() {
        RuntimeHandle handle = newRuntime(SCRIPT_CALC_CALL, SCRIPT_CALC_FINAL);
        handle.run("s-followup", "帮我算 (12+8)*3");

        for (int i = 0; i < 30; i++) {
            handle.sessions().appendMessage("s-followup", Message.userInput("追问 " + i + "：继续"));
        }

        Session session = handle.sessions().get("s-followup");
        new ContextCompressor(CONFIG).compressIfNeeded(session);

        String text = TestAccess.messagesText(session) + "\n" + session.getContextSummary();
        assertTrue(text.contains("60"),
                "压缩后仍应能取到最近一次工具结果（60）。实际：" + text);

        List<ChatMessage> built = new ContextManager(CONFIG).build(session, "你是助手");
        String builtText = built.stream().map(TestAccess::contentOf).collect(Collectors.joining("\n"));
        assertTrue(builtText.contains("60"), "组装后的 context 里应包含最近一次工具结果");
    }

    @Test
    @DisplayName("超长 TOOL_RESULT 在组装 context 时被截断")
    void oversized_tool_result_is_truncated() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        Session session = sessions.getOrCreate("s-long", "A");
        sessions.appendMessage("s-long", Message.userInput("先随便问一句"));

        String huge = "X".repeat(5000);
        // Message.toolResult(String content, String traceId) —— 两参
        sessions.appendMessage("s-long",
                Message.toolResult(huge, java.util.UUID.randomUUID().toString().substring(0, 8)));
        List<ChatMessage> built = new ContextManager(CONFIG).build(session, "你是助手");
        String builtText = built.stream().map(TestAccess::contentOf).collect(Collectors.joining("\n"));

        assertTrue(builtText.length() < huge.length(),
                "超出 maxToolResultChars 的工具结果应被截断。原长=" + huge.length()
                        + "，组装后长度=" + builtText.length());
        assertFalse(builtText.contains(huge), "不应原样保留完整超长文本");
    }

    // ------------------------------------------------------------------ 辅助

    private static RuntimeHandle newRuntime(String... scripts) {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        ToolRegistry registry = ToolRegistries.defaultRegistry();
        ContextManager contextManager = new ContextManager(CONFIG);
        TraceLogger traceLogger = new TraceLogger();
        MockLlmClient llm = MockLlmClient.scripted(scripts);
        AgentRuntime runtime = new AgentRuntime(llm, registry, sessions, contextManager, traceLogger, CONFIG);
        return new RuntimeHandle(runtime, sessions, contextManager, traceLogger, llm);
    }

    record RuntimeHandle(AgentRuntime runtime,
                         SessionManager sessions,
                         ContextManager contextManager,
                         TraceLogger traceLogger,
                         MockLlmClient llm) {

        String run(String sessionId, String input) {
            sessions.getOrCreate(sessionId, "A");
            return runtime.run(sessionId, input);
        }
    }
}