package com.example.miniagent.runtime;

import com.example.miniagent.context.ContextManager;
import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolResult;
import com.example.miniagent.domain.TraceRecord;
import com.example.miniagent.llm.ChatMessage;
import com.example.miniagent.llm.LlmClient;
import com.example.miniagent.llm.LlmException;
import com.example.miniagent.llm.LlmResponse;
import com.example.miniagent.llm.OutputParser;
import com.example.miniagent.session.SessionManager;
import com.example.miniagent.session.SessionStore;
import com.example.miniagent.tool.Tool;
import com.example.miniagent.tool.ToolException;
import com.example.miniagent.tool.ToolRegistry;
import com.example.miniagent.trace.TraceLogger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Step 5：AgentRuntime 主循环测试。
 *
 * <p>三个「真实件」：真实 ToolRegistry、真实 TraceLogger、内存 SessionStore；
 * 唯一被替换掉的是 LlmClient（脚本化假实现），因为测试不能真的连网络。
 */
class AgentRuntimeTest {

    private ScriptedLlmClient llm;
    private ToolRegistry registry;
    private SessionManager sessions;
    private TraceLogger trace;
    private AgentConfig config;
    private CalculatorTool calculator;
    private WeatherTool weather;
    private TodoTool todo;

    @BeforeEach
    void setUp() {
        llm = new ScriptedLlmClient();

        registry = new ToolRegistry();
        calculator = new CalculatorTool();
        weather = new WeatherTool();
        todo = new TodoTool();
        registry.register(calculator);
        registry.register(weather);
        registry.register(todo);
        registry.register(new BoomTool());

        sessions = new SessionManager(new InMemorySessionStore());
        trace = new TraceLogger();
        config = newConfig(5);
    }

    // ==================== 用例 ====================

    @Test
    @DisplayName("T1 闲聊 → 无工具调用，直接返回 final_answer")
    void t1_chitchatDirectReply() {
        llm.enqueue("{\"thought\":\"这是闲聊，不需要工具\",\"tool_call\":null,\"final_answer\":\"你好，我是最小 Agent。\"}");

        String answer = runtime().run("s1", "你好");

        assertEquals("你好，我是最小 Agent。", answer);
        assertEquals(1, llm.calls());
        assertEquals(0, calculator.calls());
        assertTrue(toolRecords().isEmpty(), "闲聊不应产生 TraceRecord");
        Session s = sessions.get("s1");
        assertEquals(1, s.getTurnCount(), "turnCount 应累加 1");
        assertEquals(MessageType.FINAL_ANSWER, s.getMessages().get(s.getMessages().size() - 1).getType());
    }

    @Test
    @DisplayName("T2 算一下 (12+8)*3 → 1 次 calculator 调用并返回 60")
    void t2_calculatorCalledOnce() {
        llm.enqueue("{\"thought\":\"需要计算\",\"tool_call\":{\"name\":\"calculator\",\"arguments\":{\"expression\":\"(12+8)*3\"}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"工具返回 60\",\"tool_call\":null,\"final_answer\":\"结果是 60\"}");

        String answer = runtime().run("s2", "算一下 (12+8)*3");

        assertEquals("结果是 60", answer);
        assertEquals(1, calculator.calls());
        assertEquals(2, llm.calls());
        assertTrue(lastToolResult("s2").contains("60"), "工具结果应是 60");
        assertEquals("success", toolRecords().get(0).getStatus());
    }

    @Test
    @DisplayName("T3 未知工具 → 返回可用工具提示，不抛异常")
    void t3_unknownTool() {
        llm.enqueue("{\"thought\":\"我猜有个搜索工具\",\"tool_call\":{\"name\":\"search_web\",\"arguments\":{\"q\":\"mini agent\"}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"这个工具不存在\",\"tool_call\":null,\"final_answer\":\"我没有联网搜索工具，只能直接回答。\"}");

        String answer = assertDoesNotThrow(() -> runtime().run("s3", "帮我搜一下 mini agent"));

        assertEquals("我没有联网搜索工具，只能直接回答。", answer);
        String observation = lastToolResult("s3");
        assertTrue(observation.contains("未知工具 search_web"), "应提示未知工具名");
        assertTrue(observation.contains("calculator"), "应列出可用工具清单");
        assertEquals("error", toolRecords().get(0).getStatus());
        assertEquals(2, llm.calls());
    }

    @Test
    @DisplayName("T4 工具抛异常 → success=false 且 loop 继续，模型随后给出答案")
    void t4_toolThrows() {
        llm.enqueue("{\"thought\":\"试一下 boom\",\"tool_call\":{\"name\":\"boom\",\"arguments\":{}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"工具挂了，改为直接回答\",\"tool_call\":null,\"final_answer\":\"该工具暂时不可用，我直接回答你。\"}");

        String answer = assertDoesNotThrow(() -> runtime().run("s4", "试一下 boom"));

        assertEquals("该工具暂时不可用，我直接回答你。", answer);
        List<TraceRecord> records = toolRecords();
        assertEquals(1, records.size());
        assertEquals("error", records.get(0).getStatus());
        assertNotNull(records.get(0).getError());
        assertTrue(records.get(0).getError().contains("boom 炸了"));
        assertTrue(lastToolResult("s4").contains("boom 炸了"));
        assertEquals(2, llm.calls(), "工具失败后应继续下一轮，而不是立刻返回");
    }

    @Test
    @DisplayName("T5 达到 maxLoopTurns → 返回包含“最大轮次”的文本")
    void t5_maxLoopTurns() {
        config = newConfig(3);
        for (int i = 0; i < 3; i++) {
            llm.enqueue("{\"thought\":\"继续算\",\"tool_call\":{\"name\":\"calculator\",\"arguments\":{\"expression\":\""
                    + (i + 1) + "+1\"}},\"final_answer\":null}");
        }

        String answer = assertDoesNotThrow(() -> runtime().run("s5", "一直帮我算"));

        assertTrue(answer.contains("已达到最大轮次限制"), "应返回最大轮次文本，实际：" + answer);
        assertTrue(answer.contains("3"));
        assertEquals(3, llm.calls());
        assertEquals(3, calculator.calls());
    }

    @Test
    @DisplayName("T6 连续解析失败 → 返回格式异常提示")
    void t6_parseFailures() {
        llm.enqueue("这不是 JSON");
        llm.enqueue("这也不是 JSON");
        AgentRuntime rt = new AgentRuntime(llm, registry, sessions, new ContextManager(config),
                trace, config, new AlwaysFailParser());

        String answer = assertDoesNotThrow(() -> rt.run("s6", "你好"));

        assertEquals("LLM 输出格式异常，请重试", answer);
        assertEquals(2, llm.calls(), "第一次失败再给一次机会，第二次失败即终止");
    }

    @Test
    @DisplayName("T7 每轮调用都产生 TraceRecord（断言数量与 status）")
    void t7_tracePerToolCall() {
        llm.enqueue("{\"thought\":\"先算\",\"tool_call\":{\"name\":\"calculator\",\"arguments\":{\"expression\":\"6*7\"}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"再试 boom\",\"tool_call\":{\"name\":\"boom\",\"arguments\":{}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"结束\",\"tool_call\":null,\"final_answer\":\"算完了，boom 失败了。\"}");

        String answer = assertDoesNotThrow(() -> runtime().run("s7", "先算 6*7，再试 boom"));

        assertEquals("算完了，boom 失败了。", answer);
        List<TraceRecord> records = toolRecords();
        assertEquals(2, records.size(), "两次工具调用应有 2 条 TraceRecord");
        assertEquals("calculator", records.get(0).getToolName());
        assertEquals("success", records.get(0).getStatus());
        assertEquals(1, records.get(0).getTurn());
        assertEquals(8, records.get(0).getTraceId().length(), "traceId 应是 UUID 前 8 位");
        assertEquals("boom", records.get(1).getToolName());
        assertEquals("error", records.get(1).getStatus());
        assertEquals(2, records.get(1).getTurn());
    }

    @Test
    @DisplayName("T8 两次连续工具调用（查天气 → 记待办）能顺序完成")
    void t8_twoToolsInOrder() {
        llm.enqueue("{\"thought\":\"先查天气\",\"tool_call\":{\"name\":\"get_weather\",\"arguments\":{\"city\":\"杭州\"}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"再记待办\",\"tool_call\":{\"name\":\"add_todo\",\"arguments\":{\"content\":\"买伞\"}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"都完成了\",\"tool_call\":null,\"final_answer\":\"杭州今天小雨 18℃，已记录待办：买伞。\"}");

        String answer = assertDoesNotThrow(() -> runtime().run("s8", "杭州天气怎么样？顺便记个待办：买伞"));

        assertTrue(answer.contains("买伞"));
        assertEquals(1, weather.calls());
        assertEquals(1, todo.calls());
        assertEquals(List.of("get_weather", "add_todo"), toolCallNames("s8"), "两次工具调用应顺序出现");
        assertEquals(3, llm.calls());
        assertEquals(2, toolRecords().size());
    }

    @Test
    @DisplayName("T9 必填参数缺失 → 返回校验失败说明，且工具不执行")
    void t9_missingRequiredArgument() {
        llm.enqueue("{\"thought\":\"查天气\",\"tool_call\":{\"name\":\"get_weather\",\"arguments\":{}},\"final_answer\":null}");
        llm.enqueue("{\"thought\":\"参数不对，先问城市\",\"tool_call\":null,\"final_answer\":\"请告诉我城市名，我再帮你查。\"}");

        String answer = assertDoesNotThrow(() -> runtime().run("s9", "查下天气"));

        assertTrue(answer.contains("请告诉我城市名"));
        assertTrue(lastToolResult("s9").contains("参数校验失败"));
        assertTrue(lastToolResult("s9").contains("city"));
        assertEquals(0, weather.calls(), "参数校验未通过时不应执行工具");
        assertEquals("error", toolRecords().get(0).getStatus());
    }

    // ==================== 测试辅助 ====================

    /** 用【约定 B】的主构造器创建，验证主签名可直接使用。 */
    private AgentRuntime runtime() {
        return new AgentRuntime(llm, registry, sessions, new ContextManager(config), trace, config);
    }

    private AgentConfig newConfig(int maxLoopTurns) {
        AgentConfig c = new AgentConfig();
        c.setBaseUrl("http://localhost:8080/v1/chat/completions");
        c.setApiKey("test-key");
        c.setModel("mock-model");
        c.setMaxLoopTurns(maxLoopTurns);
        c.setMaxContextTurns(20);
        c.setMaxContextChars(20000);
        c.setRetryCount(1);
        c.setTimeoutSeconds(30);
        return c;
    }

    /** 只取「工具调用」产生的记录；若你的 TraceLogger.logTurn 也进 all()，这里自动把它过滤掉。 */
    private List<TraceRecord> toolRecords() {
        List<TraceRecord> result = new ArrayList<>();
        for (TraceRecord r : trace.all()) {
            if (r.getToolName() != null && !r.getToolName().isBlank()) {
                result.add(r);
            }
        }
        return result;
    }

    private String lastToolResult(String sessionId) {
        List<Message> messages = sessions.get(sessionId).getMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            Message m = messages.get(i);
            if (m.getType() == MessageType.TOOL_RESULT) {
                return m.getContent() == null ? "" : m.getContent();
            }
        }
        return "";
    }

    private List<String> toolCallNames(String sessionId) {
        List<String> names = new ArrayList<>();
        for (Message m : sessions.get(sessionId).getMessages()) {
            if (m.getType() == MessageType.TOOL_CALL && m.getToolCall() != null) {
                names.add(m.getToolCall().getName());
            }
        }
        return names;
    }

    // ==================== 测试替身 ====================

    /** 脚本化假 LLM：按预置顺序返回原始 JSON，脚本用完就抛 LlmException。 */
    static class ScriptedLlmClient implements LlmClient {

        private final Deque<String> script = new ArrayDeque<>();
        private final List<List<ChatMessage>> received = new ArrayList<>();
        private int calls = 0;

        void enqueue(String rawJson) {
            script.add(rawJson);
        }

        int calls() {
            return calls;
        }

        List<List<ChatMessage>> received() {
            return received;
        }

        @Override
        public String chat(List<ChatMessage> messages, String toolsSchemaJson) throws LlmException {
            calls++;
            received.add(messages);
            if (script.isEmpty()) {
                throw new LlmException("ScriptedLlmClient 脚本已用完（第 " + calls + " 次调用没有预置响应）");
            }
            return script.poll();
        }
    }

    /** 永远解析失败的 OutputParser，用来稳定复现「连续解析失败」这条路径。 */
    static class AlwaysFailParser extends OutputParser {
        @Override
        public LlmResponse parse(String raw) {
            throw new IllegalArgumentException("测试用：强制解析失败");
        }
    }

    /** calculator：真算，支持整数 + - * / 与括号。 */
    static class CalculatorTool implements Tool {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String name() {
            return "calculator";
        }

        @Override
        public String description() {
            return "计算一个只包含整数、+ - * / 与括号的算术表达式，返回计算结果";
        }

        @Override
        public Map<String, Object> parametersSchema() {
            Map<String, Object> expression = new LinkedHashMap<>();
            expression.put("type", "string");
            expression.put("description", "算术表达式，例如 (12+8)*3");
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("expression", expression);
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("expression"));
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments) throws ToolException {
            calls.incrementAndGet();
            String expression = String.valueOf(arguments.get("expression"));
            try {
                return ToolResult.ok(String.valueOf(eval(expression)), 1L);
            } catch (RuntimeException e) {
                return ToolResult.fail("表达式无法计算：" + expression, 1L);
            }
        }

        int calls() {
            return calls.get();
        }

        /** 极简递归下降求值器：只处理整数与 + - * /。 */
        static long eval(String expression) {
            final String s = expression.replace(" ", "");
            final int[] pos = {0};

            class Parser {
                long expr() {
                    long value = term();
                    while (pos[0] < s.length()) {
                        char c = s.charAt(pos[0]);
                        if (c == '+') {
                            pos[0]++;
                            value += term();
                        } else if (c == '-') {
                            pos[0]++;
                            value -= term();
                        } else {
                            break;
                        }
                    }
                    return value;
                }

                long term() {
                    long value = factor();
                    while (pos[0] < s.length()) {
                        char c = s.charAt(pos[0]);
                        if (c == '*') {
                            pos[0]++;
                            value *= factor();
                        } else if (c == '/') {
                            pos[0]++;
                            value /= factor();
                        } else {
                            break;
                        }
                    }
                    return value;
                }

                long factor() {
                    char c = s.charAt(pos[0]);
                    if (c == '(') {
                        pos[0]++;
                        long value = expr();
                        if (pos[0] < s.length() && s.charAt(pos[0]) == ')') {
                            pos[0]++;
                        }
                        return value;
                    }
                    if (c == '-') {
                        pos[0]++;
                        return -factor();
                    }
                    int start = pos[0];
                    while (pos[0] < s.length() && Character.isDigit(s.charAt(pos[0]))) {
                        pos[0]++;
                    }
                    return Long.parseLong(s.substring(start, pos[0]));
                }
            }
            return new Parser().expr();
        }
    }

    /** get_weather：必填 city。 */
    static class WeatherTool implements Tool {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String name() {
            return "get_weather";
        }

        @Override
        public String description() {
            return "查询指定城市今天的天气";
        }

        @Override
        public Map<String, Object> parametersSchema() {
            Map<String, Object> city = new LinkedHashMap<>();
            city.put("type", "string");
            city.put("description", "城市名，例如 杭州");
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("city", city);
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("city"));
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments) throws ToolException {
            calls.incrementAndGet();
            String city = String.valueOf(arguments.get("city"));
            return ToolResult.ok(city + "：小雨，18℃", 2L);
        }

        int calls() {
            return calls.get();
        }
    }

    /** add_todo：必填 content。 */
    static class TodoTool implements Tool {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String name() {
            return "add_todo";
        }

        @Override
        public String description() {
            return "记录一条待办事项";
        }

        @Override
        public Map<String, Object> parametersSchema() {
            Map<String, Object> content = new LinkedHashMap<>();
            content.put("type", "string");
            content.put("description", "待办内容");
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("content", content);
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("content"));
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments) throws ToolException {
            calls.incrementAndGet();
            String content = String.valueOf(arguments.get("content"));
            return ToolResult.ok("已记录待办：" + content, 1L);
        }

        int calls() {
            return calls.get();
        }
    }

    /** boom：执行必抛 ToolException，用来验证异常路径。 */
    static class BoomTool implements Tool {

        @Override
        public String name() {
            return "boom";
        }

        @Override
        public String description() {
            return "一个总是失败的工具，仅用于演示异常处理";
        }

        @Override
        public Map<String, Object> parametersSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", new LinkedHashMap<String, Object>());
            schema.put("required", List.of());
            return schema;
        }

        @Override
        public ToolResult execute(Map<String, Object> arguments) throws ToolException {
            throw new ToolException("boom 炸了：模拟工具内部失败");
        }
    }

    /** 测试用内存存储（若 session 主代码里已有可复用的 InMemorySessionStore，把这个内部类删掉即可）。 */
    static class InMemorySessionStore implements SessionStore {

        private final Map<String, Session> byId = new LinkedHashMap<>();

        @Override
        public Session getOrCreate(String sessionId, String userId) {
            Session existed = byId.get(sessionId);
            if (existed != null) {
                return existed;
            }
            Session created = new Session(sessionId, userId, new ArrayList<>(), "", 0, System.currentTimeMillis());
            byId.put(sessionId, created);
            return created;
        }

        @Override
        public Optional<Session> find(String sessionId) {
            return Optional.ofNullable(byId.get(sessionId));
        }

        @Override
        public void save(Session session) {
            byId.put(session.getSessionId(), session);
        }

        @Override
        public List<Session> listByUser(String userId) {
            List<Session> result = new ArrayList<>();
            for (Session s : byId.values()) {
                if (Objects.equals(userId, s.getUserId())) {
                    result.add(s);
                }
            }
            return result;
        }
    }
}