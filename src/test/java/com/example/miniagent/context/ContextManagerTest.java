package com.example.miniagent.context;

import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Role;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;
import com.example.miniagent.llm.ChatMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Step 4 验收用例（7 个）。
 *
 * <p>如果 domain 的 Message/ToolCall 不是 getter/setter 而是 public 字段，
 * 只需要改下面 m(...) 与 toolCall(...) 两个适配方法，其余代码无需改动。
 */
class ContextManagerTest {

    // ================================================================ 适配层（只改这一处）

    /**
     * 统一构造 Message。
     * 你项目里的 Message 还有静态工厂（Message.userInput / assistantText / thought / toolCall / toolResult / finalAnswer），
     * 用工厂更省事，但那需要额外的 traceId 参数，所以测试里统一走 setter，便于集中适配。
     */
    private static Message m(Role role, MessageType type, String content) {
        Message msg = new Message();
        msg.setRole(role);
        msg.setType(type);
        msg.setContent(content);
        return msg;
    }

    private static Message toolCall(String name, Map<String, Object> args) {
        Message msg = m(Role.ASSISTANT, MessageType.TOOL_CALL, "");
        ToolCall call = new ToolCall();
        call.setName(name);
        call.setArguments(args);
        msg.setToolCall(call);
        return msg;
    }

    private static Message user(String content) {
        return m(Role.USER, MessageType.USER_INPUT, content);
    }

    private static Message thought(String content) {
        return m(Role.ASSISTANT, MessageType.THOUGHT, content);
    }

    private static Message answer(String content) {
        return m(Role.ASSISTANT, MessageType.FINAL_ANSWER, content);
    }

    private static Message toolResult(String content) {
        return m(Role.TOOL, MessageType.TOOL_RESULT, content);
    }

    private static AgentConfig config(int maxLoopTurns, int maxContextTurns, int maxContextChars) {
        AgentConfig c = new AgentConfig();
        c.setMaxLoopTurns(maxLoopTurns);
        c.setMaxContextTurns(maxContextTurns);
        c.setMaxContextChars(maxContextChars);
        return c;
    }

    private static Session session(String sessionId, List<Message> messages) {
        Session s = new Session();
        s.setSessionId(sessionId);
        s.setUserId("test-user");
        s.setMessages(new ArrayList<>(messages));      // 必须是可变 List，压缩会替换它
        return s;
    }

    // ================================================================ 断言小工具

    private static boolean containsExact(List<ChatMessage> chat, String role, String content) {
        return chat.stream().anyMatch(c -> role.equals(c.getRole()) && content.equals(c.getContent()));
    }

    private static int totalChars(List<ChatMessage> chat) {
        return chat.stream().mapToInt(c -> c.getContent() == null ? 0 : c.getContent().length()).sum();
    }

    /** 上下文里是否存在"没有对应 TOOL_CALL 的孤立 tool 消息"。 */
    private static boolean hasOrphanToolResult(List<ChatMessage> chat) {
        for (int i = 0; i < chat.size(); i++) {
            ChatMessage c = chat.get(i);
            if (!"tool".equals(c.getRole())) {
                continue;
            }
            boolean pairOk = i > 0
                    && "assistant".equals(chat.get(i - 1).getRole())
                    && chat.get(i - 1).getContent() != null
                    && chat.get(i - 1).getContent().startsWith("调用工具 ");
            if (!pairOk) {
                return true;
            }
        }
        return false;
    }

    /** 会话里是否存在孤立的 TOOL_RESULT（压缩后也必须是成对状态）。 */
    private static boolean hasOrphanToolResultInSession(Session s) {
        List<Message> messages = s.getMessages();
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).getType() != MessageType.TOOL_RESULT) {
                continue;
            }
            if (i == 0 || messages.get(i - 1) == null
                    || messages.get(i - 1).getType() != MessageType.TOOL_CALL) {
                return true;
            }
        }
        return false;
    }

    // ================================================================ T1

    @Test
    @DisplayName("T1 空会话只返回 system（有摘要时再加一条摘要）")
    void t1_emptySession() {
        ContextManager manager = new ContextManager(config(5, 10, 100000));
        Session s = session("s-t1", List.of());

        List<ChatMessage> chat = manager.build(s, "你是最小可用助手");
        assertEquals(1, chat.size());
        assertEquals("system", chat.get(0).getRole());
        assertEquals("你是最小可用助手", chat.get(0).getContent());

        // 有长期记忆时：system + 摘要
        s.setContextSummary("之前用户问过北京的天气。");
        List<ChatMessage> chat2 = manager.build(s, "你是最小可用助手");
        assertEquals(2, chat2.size());
        assertEquals("system", chat2.get(0).getRole());
        assertEquals("system", chat2.get(1).getRole());
        assertEquals("【历史摘要】之前用户问过北京的天气。", chat2.get(1).getContent());
    }

    // ================================================================ T2

    @Test
    @DisplayName("T2 正常会话的映射与 role 顺序")
    void t2_mappingAndOrder() {
        ContextManager manager = new ContextManager(config(5, 10, 100000));
        Session s = session("s-t2", List.of(
                user("北京天气怎么样"),
                thought("需要调用天气工具"),
                toolCall("weather", Map.of("city", "北京")),
                toolResult("北京 晴 25℃"),
                answer("北京今天晴，25℃")));

        List<ChatMessage> chat = manager.build(s, "sys");

        assertEquals(6, chat.size());
        assertEquals("system", chat.get(0).getRole());
        assertEquals("user", chat.get(1).getRole());
        assertEquals("北京天气怎么样", chat.get(1).getContent());
        assertEquals("assistant", chat.get(2).getRole());
        assertEquals("[思考] 需要调用天气工具", chat.get(2).getContent());
        assertEquals("assistant", chat.get(3).getRole());
        assertEquals("调用工具 weather 参数 {\"city\":\"北京\"}", chat.get(3).getContent());
        assertEquals("tool", chat.get(4).getRole());
        assertEquals("工具返回：北京 晴 25℃", chat.get(4).getContent());
        assertEquals("assistant", chat.get(5).getRole());
        assertEquals("北京今天晴，25℃", chat.get(5).getContent());
        assertFalse(hasOrphanToolResult(chat));
    }

    // ================================================================ T3

    @Test
    @DisplayName("T3 超过 maxContextTurns 时旧消息被裁剪、最近消息保留")
    void t3_trimByTurns() {
        ContextManager manager = new ContextManager(config(8, 2, 100000));
        Session s = session("s-t3", List.of(
                user("问题-1"), answer("答案-1"),
                user("问题-2"), answer("答案-2"),
                user("问题-3"), answer("答案-3"),
                user("问题-4"), answer("答案-4")));

        List<ChatMessage> chat = manager.build(s, "sys");

        // 最早的轮次已不在业务消息里（只能以摘要形式存在）
        assertFalse(containsExact(chat, "user", "问题-1"));
        assertFalse(containsExact(chat, "assistant", "答案-1"));
        assertFalse(containsExact(chat, "user", "问题-2"));
        assertFalse(containsExact(chat, "assistant", "答案-2"));
        // 最近一轮必须完整保留
        assertEquals("user", chat.get(chat.size() - 2).getRole());
        assertEquals("问题-4", chat.get(chat.size() - 2).getContent());
        assertEquals("assistant", chat.get(chat.size() - 1).getRole());
        assertEquals("答案-4", chat.get(chat.size() - 1).getContent());
        // 首条是 system；条数下降；条数不超过 maxContextTurns×2
        assertEquals("system", chat.get(0).getRole());
        assertTrue(chat.size() < 8);
        assertTrue(chat.size() <= 2 * 2);
        assertNotNull(s.getContextSummary());
        assertTrue(s.getContextSummary().contains("问题-1"));
        assertTrue(s.getMessages().size() < 8);
    }

    // ================================================================ T4

    @Test
    @DisplayName("T4 超长 ToolResult 被截断且带截断标记")
    void t4_truncateLongToolResult() {
        int limit = 50;
        ContextManager manager = new ContextManager(config(8, 10, 100000), limit);
        String longResult = "R".repeat(200);
        Session s = session("s-t4", List.of(
                user("帮我把这 200 个字符算一下"),
                toolCall("calculator", Map.of("expr", "1+1")),
                toolResult(longResult)));

        List<ChatMessage> chat = manager.build(s, "sys");

        assertEquals(4, chat.size());
        ChatMessage tool = chat.get(3);
        assertEquals("tool", tool.getRole());
        assertEquals("工具返回：" + "R".repeat(limit) + "...(已截断)", tool.getContent());
        assertTrue(tool.getContent().endsWith("...(已截断)"));
    }

    // ================================================================ T5

    @Test
    @DisplayName("T5 触发压缩后 contextSummary 非空、messages 数量下降")
    void t5_compressFoldsOldMessages() {
        AgentConfig cfg = config(8, 2, 100000);
        Session s = session("s-t5", List.of(
                user("帮我算 30+30"),
                toolCall("calculator", Map.of("expr", "30+30")),
                toolResult("60"),
                answer("结果是 60"),
                user("那明天呢？"),
                answer("明天也一样")));

        int before = s.getMessages().size();
        ContextCompressor compressor = new ContextCompressor(cfg);
        compressor.compressIfNeeded(s);

        assertTrue(s.getMessages().size() < before);
        assertNotNull(s.getContextSummary());
        assertFalse(s.getContextSummary().isBlank());
        assertTrue(s.getContextSummary().startsWith("[早期对话摘要]"));
        assertTrue(s.getContextSummary().contains("calculator"));
        assertTrue(s.getContextSummary().contains("60"));
        assertFalse(hasOrphanToolResultInSession(s));

        // 压缩后再组装：追问"那明天呢？"仍在上下文里（历史问题已折叠进摘要）
        ContextManager manager = new ContextManager(cfg);
        List<ChatMessage> chat = manager.build(s, "sys");
        assertEquals("system", chat.get(0).getRole());
        assertTrue(chat.stream().anyMatch(c -> "user".equals(c.getRole()) && "那明天呢？".equals(c.getContent())));
        assertTrue(chat.stream().anyMatch(c -> "system".equals(c.getRole())
                && c.getContent() != null && c.getContent().startsWith("【历史摘要】")));
        assertFalse(hasOrphanToolResult(chat));
    }

    // ================================================================ T6

    @Test
    @DisplayName("T6 TOOL_CALL 与 TOOL_RESULT 成对保留（边界数据验证）")
    void t6_toolCallAndResultStayTogether() {
        // ---- 情形 A：保留窗口边界正好落在一个 TOOL_RESULT 上 → 整对保留，不留孤立结果 ----
        AgentConfig cfgA = config(8, 2, 100000);
        Session sA = session("s-t6a", List.of(
                user("第一轮问题"),
                toolCall("calculator", Map.of("expr", "1+1")),
                toolResult("2"),
                user("第二轮问题"),
                toolCall("calculator", Map.of("expr", "2+2")),
                toolResult("4")));

        ContextManager managerA = new ContextManager(cfgA);
        List<ChatMessage> chatA = managerA.build(sA, "sys");

        assertFalse(hasOrphanToolResult(chatA));
        assertFalse(hasOrphanToolResultInSession(sA));
        // 最近一轮的工具调用与结果都在（2+2 → 4）
        assertTrue(chatA.stream().anyMatch(c -> c.getContent() != null
                && c.getContent().startsWith("调用工具 calculator") && c.getContent().contains("2+2")));
        assertTrue(chatA.stream().anyMatch(c -> c.getContent() != null
                && c.getContent().startsWith("工具返回：") && c.getContent().contains("4")));
        // 被折叠掉的那一对：调用与结果同时消失，绝不只留一个
        assertFalse(chatA.stream().anyMatch(c -> c.getContent() != null && c.getContent().contains("1+1")));

        // ---- 情形 B：字符限额把切点逼到 TOOL_RESULT 上 → 整对一起折叠 ----
        AgentConfig cfgB = config(8, 10, 12);
        Message longCall = toolCall("calculator", Map.of("expr", "1+1"));
        longCall.setContent("abcdefghijklmnopqrstuvwxyz0123456789");     // 36 字符，用来把切点逼到结果上
        Session sB = session("s-t6b", List.of(
                user("问题"),                                             // 2 字符
                longCall,                                                 // 36 字符
                toolResult("结果"),                                        // 2 字符
                user("追问")));                                            // 2 字符

        new ContextCompressor(cfgB).compressIfNeeded(sB);
        assertFalse(hasOrphanToolResultInSession(sB));

        ContextManager managerB = new ContextManager(cfgB);
        List<ChatMessage> chatB = managerB.build(sB, "追问");
        assertFalse(hasOrphanToolResult(chatB));
        // 成对折叠：调用与结果都不在上下文里
        assertFalse(chatB.stream().anyMatch(c -> c.getContent() != null && c.getContent().startsWith("调用工具")));
        assertFalse(chatB.stream().anyMatch(c -> c.getContent() != null && c.getContent().startsWith("工具返回：")));
        // 当前轮用户输入仍在（追问的前提）
        assertTrue(chatB.stream().anyMatch(c -> "user".equals(c.getRole()) && "追问".equals(c.getContent())));
        // 折叠进摘要的信息里保留了工具名
        assertTrue(chatB.stream().anyMatch(c -> "system".equals(c.getRole())
                && c.getContent() != null && c.getContent().contains("calculator")));
    }

    // ================================================================ T7

    @Test
    @DisplayName("T7 总字符数超限时 Thought 优先被丢弃")
    void t7_thoughtDroppedFirst() {
        String systemPrompt = "S".repeat(200);                            // 让超限来自 system prompt
        AgentConfig cfg = config(8, 10, 300);                             // 条数不限制，只限制 300 字符
        Session s = session("s-t7", List.of(
                user("问题一"),
                thought("T".repeat(120)),
                user("问题二"),
                thought("T".repeat(120)),
                answer("答案二")));

        ContextManager manager = new ContextManager(cfg);
        List<ChatMessage> chat = manager.build(s, systemPrompt);

        // 会话本身没触发压缩（249 ≤ 300），超限来自 system prompt + 前缀开销
        assertTrue(s.getContextSummary() == null || s.getContextSummary().isBlank());
        // Thought 是最先被丢掉的
        assertFalse(chat.stream().anyMatch(c -> c.getContent() != null && c.getContent().startsWith("[思考] ")));
        // 用户输入与最终回答仍然保留
        assertTrue(chat.stream().anyMatch(c -> "user".equals(c.getRole()) && "问题一".equals(c.getContent())));
        assertTrue(chat.stream().anyMatch(c -> "user".equals(c.getRole()) && "问题二".equals(c.getContent())));
        assertEquals("答案二", chat.get(chat.size() - 1).getContent());
        assertEquals(4, chat.size());
        // 裁剪后回到限额内
        assertTrue(totalChars(chat) <= 300);
        assertEquals("system", chat.get(0).getRole());
    }
}