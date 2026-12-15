package com.example.miniagent.runtime;

import com.example.miniagent.context.ContextManager;
import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.TraceRecord;
import com.example.miniagent.llm.ChatMessage;
import com.example.miniagent.llm.MockLlmClient;
import com.example.miniagent.session.InMemorySessionStore;
import com.example.miniagent.session.SessionManager;
import com.example.miniagent.testsupport.TestAccess;
import com.example.miniagent.tool.ToolRegistry;
import com.example.miniagent.tool.ToolRegistries;
import com.example.miniagent.trace.TraceLogger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC7 Runtime 循环、决策、终止与异常")
class RuntimeLoopTest {

    /** 同 TC6：参数顺序按字段声明顺序。 */
    private static final AgentConfig CONFIG = new AgentConfig(
            "http://localhost:1/v1/chat/completions", "mock", "test-model",
            3, 10, 4000, 1, 10);

    private static final String SCRIPT_CALC_CALL = """
            {"thought":"需要计算","tool_call":{"name":"calculator","arguments":{"expression":"(12+8)*3"}},"final_answer":null}
            """.strip();

    private static final String SCRIPT_CALC_FINAL = """
            {"thought":"拿到结果","tool_call":null,"final_answer":"计算结果是 60"}
            """.strip();

    // ---------------------------------------------------------------- 场景 A

    @Test
    @DisplayName("场景 A：只有 final_answer 时直接回复，不产生工具 trace")
    void scenario_a_direct_reply() {
        Handle handle = newRuntime("""
                {"thought":"直接回答","tool_call":null,"final_answer":"你好"}
                """.strip());

        String answer = assertDoesNotThrow(() -> handle.run("s-a", "你好"), "run 不应抛异常");
        assertNotNull(answer);
        assertTrue(answer.contains("你好"), "应返回最终答案，实际：" + answer);
        assertTrue(handle.traceLogger().all().isEmpty(),
                "直接回复不应产生工具 trace，实际条数=" + handle.traceLogger().all().size());
    }

    // ---------------------------------------------------------------- 场景 B

    @Test
    @DisplayName("场景 B：调 calculator 后返回包含 60")
    void scenario_b_single_tool_call() {
        Handle handle = newRuntime(SCRIPT_CALC_CALL, SCRIPT_CALC_FINAL);

        String answer = assertDoesNotThrow(() -> handle.run("s-b", "帮我算 (12+8)*3"));
        assertNotNull(answer);
        assertTrue(answer.contains("60"), "应包含计算结果 60，实际：" + answer);

        List<TraceRecord> records = handle.traceLogger().all();
        assertEquals(1, records.size(), "一次工具调用应产生恰好 1 条 TraceRecord");
        assertEquals("calculator", TestAccess.toolNameOf(records.get(0)));
        assertEquals("success", TestAccess.statusOf(records.get(0)));
    }

    // ---------------------------------------------------------------- 场景 C

    @Test
    @DisplayName("场景 C：调用未知工具时给出可用工具提示，不抛异常")
    void scenario_c_unknown_tool() {
        Handle handle = newRuntime("""
                {"thought":"试试未知工具","tool_call":{"name":"foobar","arguments":{}},"final_answer":null}
                """.strip(), """
                {"thought":"知道了","tool_call":null,"final_answer":"这个工具不存在，我换个方式回答。"}
                """.strip());

        String answer = assertDoesNotThrow(() -> handle.run("s-c", "用 foobar 做点事"), "run 不应抛异常");
        assertNotNull(answer);
        assertFalse(answer.isBlank(), "应返回非空文本");
        TestAccess.assertContainsAny(answer, "可用工具", "不存在", "未知", "无法", "foobar");
    }

    // ---------------------------------------------------------------- 场景 D

    @Test
    @DisplayName("场景 D：连续调用工具超过 maxLoopTurns 后终止（脚本按上限自动生成）")
    void scenario_d_loop_limit() {
        int limit = CONFIG.getMaxLoopTurns();
        assertTrue(limit > 0, "maxLoopTurns 应大于 0，实际=" + limit);

        // 多备 1 条工具调用脚本，确保一定会撞上轮次上限；末尾再放一条最终答案兜底
        String[] scripts = new String[limit + 2];
        for (int i = 0; i <= limit; i++) {
            scripts[i] = SCRIPT_CALC_CALL;
        }
        scripts[limit + 1] = SCRIPT_CALC_FINAL;

        Handle handle = newRuntime(scripts);
        String answer = assertDoesNotThrow(() -> handle.run("s-d", "一直算下去别停"), "run 不应抛异常");

        assertNotNull(answer);
        assertFalse(answer.isBlank(), "超限时也应返回可读文本");
        TestAccess.assertContainsAny(answer, "最大轮次", "轮次", "上限", "循环", "超出", "达到");
    }

    // ---------------------------------------------------------------- 场景 E

    @Test
    @DisplayName("场景 E：LLM 输出不可解析时给出格式异常提示，run 不抛异常")
    void scenario_e_unparsable_output() {
        // 给足 3 条坏脚本，确保触发 MAX_PARSE_FAILURES(=2) 后终止
        Handle handle = newRuntime("这不是JSON", "还是不是JSON", "依然不是JSON");

        String answer = assertDoesNotThrow(() -> handle.run("s-e", "随便问"), "格式异常时 run 不应抛异常");
        assertNotNull(answer);
        assertFalse(answer.isBlank(), "格式异常时应返回可读提示");
        TestAccess.assertContainsAny(answer, "格式", "解析", "无法", "失败", "异常");
    }

    // ---------------------------------------------------------------- 场景 F

    @Test
    @DisplayName("场景 F：查天气 + 记待办 + 总结，两条工具记录 status 均为 success")
    void scenario_f_multi_tool_chain() {
        // 契约：run() 收到带 final_answer 的响应即返回；
        // 所以“一轮内的多步”= 若干个 tool_call 响应 + 1 个 final_answer 响应。
        Handle handle = newRuntime(
                """
                        {"thought":"先查天气","tool_call":{"name":"weather","arguments":{"city":"上海"}},"final_answer":null}
                        """.strip(),
                """
                        {"thought":"再记待办","tool_call":{"name":"todo","arguments":{"action":"add","content":"写周报"}},"final_answer":null}
                        """.strip(),
                """
                        {"thought":"两步都完成，输出总结","tool_call":null,"final_answer":"总结：已查上海天气（晴），并把「写周报」记入待办。"}
                        """.strip());

        String answer = assertDoesNotThrow(() -> handle.run("s-f", "帮我查上海天气，然后记个待办：写周报"));
        assertNotNull(answer, "run 不应返回 null");
        assertTrue(answer.contains("总结"), "末轮应返回总结文本，实际：" + answer);

        List<TraceRecord> records = handle.traceLogger().all();
        assertEquals(2, records.size(), "两步工具链应产生 2 条 TraceRecord，实际：" + records.size());
        for (TraceRecord record : records) {
            assertEquals("success", TestAccess.statusOf(record),
                    "工具 " + TestAccess.toolNameOf(record) + " 应成功");
            assertTrue(TestAccess.latencyOf(record) >= 0, "耗时不应为负");
        }
        Set<String> toolNames = records.stream().map(TestAccess::toolNameOf).collect(Collectors.toSet());
        assertTrue(toolNames.containsAll(Set.of("weather", "todo")),
                "应分别调用 weather 与 todo，实际：" + toolNames);
    }

    // ---------------------------------------------------------------- 场景 G

    @Test
    @DisplayName("场景 G：循环结束后 Session 含 USER_INPUT/TOOL_CALL/TOOL_RESULT/FINAL_ANSWER")
    void scenario_g_session_message_types() {
        Handle handle = newRuntime(SCRIPT_CALC_CALL, SCRIPT_CALC_FINAL);
        handle.run("s-g", "帮我算 (12+8)*3");

        Session session = handle.sessions().get("s-g");
        Set<MessageType> types = EnumSet.noneOf(MessageType.class);
        for (var message : session.getMessages()) {
            types.add(message.getType());
        }

        assertTrue(types.contains(MessageType.USER_INPUT), "应含 USER_INPUT，实际：" + types);
        assertTrue(types.contains(MessageType.TOOL_CALL), "应含 TOOL_CALL，实际：" + types);
        assertTrue(types.contains(MessageType.TOOL_RESULT), "应含 TOOL_RESULT，实际：" + types);
        assertTrue(types.contains(MessageType.FINAL_ANSWER), "应含 FINAL_ANSWER，实际：" + types);
    }

    @Test
    @DisplayName("场景 G2：Session 记录 THOUGHT（★ 唯一可能因生产代码缺口而红）")
    void scenario_g2_session_records_thought() {
        Handle handle = newRuntime(SCRIPT_CALC_CALL, SCRIPT_CALC_FINAL);
        handle.run("s-g2", "帮我算 (12+8)*3");

        Session session = handle.sessions().get("s-g2");
        List<Object> types = session.getMessages().stream().map(m -> (Object) m.getType()).toList();

        assertTrue(types.contains(MessageType.THOUGHT),
                "Session 未记录 THOUGHT 消息，见缺陷清单 #1。实际消息类型：" + types);
    }

    // ---------------------------------------------------------------- 辅助

    private static Handle newRuntime(String... scripts) {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        ToolRegistry registry = ToolRegistries.defaultRegistry();
        ContextManager contextManager = new ContextManager(CONFIG);
        TraceLogger traceLogger = new TraceLogger();
        MockLlmClient llm = MockLlmClient.scripted(scripts);
        AgentRuntime runtime = new AgentRuntime(llm, registry, sessions, contextManager, traceLogger, CONFIG);
        return new Handle(runtime, sessions, traceLogger, llm);
    }

    record Handle(AgentRuntime runtime,
                  SessionManager sessions,
                  TraceLogger traceLogger,
                  MockLlmClient llm) {

        String run(String sessionId, String input) {
            sessions.getOrCreate(sessionId, "A");
            return runtime.run(sessionId, input);
        }

        List<List<ChatMessage>> receivedCalls() {
            return llm.receivedCalls();
        }
    }
}