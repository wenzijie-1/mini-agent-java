package com.example.miniagent.session;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Role;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionStoreTest {

    @TempDir
    Path tempDir;

    private String sessionDir() {
        return tempDir.resolve("sessions").toString();
    }

    /** 全测试类唯一构造 ToolCall 的地方：按 no-arg 构造 + setter 写。 */
    private static ToolCall newToolCall(String name, Map<String, Object> arguments) {
        ToolCall call = new ToolCall();
        call.setName(name);
        call.setArguments(arguments);
        return call;
    }

    private static int size(Session session) {
        List<Message> messages = session.getMessages();
        return messages == null ? 0 : messages.size();
    }

    private static boolean contains(Session session, String keyword) {
        List<Message> messages = session.getMessages();
        if (messages == null) {
            return false;
        }
        for (Message message : messages) {
            String content = message.getContent();
            if (content != null && content.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("T1 相同 sessionId 两次 getOrCreate 返回同一对象")
    void t1_sameSessionIdReturnsSameInstance() {
        SessionManager manager = new SessionManager(new InMemorySessionStore());

        Session first = manager.getOrCreate("s1", "A");
        Session second = manager.getOrCreate("s1", "A");

        assertSame(first, second, "同一 sessionId 必须返回同一个内存对象");
        assertSame(first.getMessages(), second.getMessages(), "messages 也必须是同一个 List 实例");

        manager.appendMessage("s1", Message.userInput("第一轮"));
        int beforeTurn = manager.get("s1").getTurnCount();
        manager.appendMessage("s1", Message.assistantText("第二轮"));

        Session third = manager.getOrCreate("s1", "A");
        assertSame(first, third);
        assertEquals(2, size(third));
        // 注意：domain.Session.addMessage 只追加消息、不递增 turnCount，
        // 所以这里用 >= 断言“单调不减”，数值本身可能是 0。
        assertTrue(third.getTurnCount() >= beforeTurn, "turnCount 必须单调不减");
    }

    @Test
    @DisplayName("T2 窗口 1(s1) 与窗口 2(s2) 的消息互不可见")
    void t2_twoWindowsAreIsolated() {
        SessionManager manager = new SessionManager(new InMemorySessionStore());

        Session s1 = manager.getOrCreate("s1", "A");
        Session s2 = manager.getOrCreate("s2", "A");
        assertNotSame(s1, s2);
        assertNotSame(s1.getMessages(), s2.getMessages(), "两个会话不能共享同一个 List 实例");

        manager.appendMessage("s1", Message.userInput("帮我查一下北京的天气"));
        manager.appendMessage("s1", Message.thought("需要调用天气工具"));
        manager.appendMessage("s2", Message.userInput("帮我写一份周报"));

        assertEquals(2, size(s1));
        assertEquals(1, size(s2));
        assertTrue(!contains(s1, "周报"), "窗口1 不应看到窗口2 的内容");
        assertTrue(!contains(s2, "天气"), "窗口2 不应看到窗口1 的内容");
    }

    @Test
    @DisplayName("T3 同一 userId 下 listByUser 返回 2 个 session 且按 createdAt 升序")
    void t3_listByUserReturnsTwoSessions() {
        SessionManager manager = new SessionManager(new InMemorySessionStore());

        manager.getOrCreate("s1", "A");
        manager.getOrCreate("s2", "A");
        manager.getOrCreate("s3", "B");

        List<Session> sessions = manager.listByUser("A");
        assertEquals(2, sessions.size());
        Set<String> ids = sessions.stream()
                .map(Session::getSessionId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertEquals(Set.of("s1", "s2"), ids);
        for (int i = 1; i < sessions.size(); i++) {
            assertTrue(sessions.get(i - 1).getCreatedAt() <= sessions.get(i).getCreatedAt(), "应按 createdAt 升序");
        }
        assertEquals(1, manager.listByUser("B").size());
    }

    @Test
    @DisplayName("T4 FileSessionStore 保存后新建 store 实例仍能读回相同内容")
    void t4_persistenceAcrossStoreInstances() {
        String dir = sessionDir();

        SessionManager first = new SessionManager(new FileSessionStore(dir));
        first.getOrCreate("s1", "A");
        first.appendMessage("s1", Message.userInput("第一句"));
        first.appendMessage("s1", Message.assistantText("第一句的回答"));
        Session s1 = first.get("s1");
        s1.setContextSummary("两句话的会话");
        first.save(s1);

        SessionManager second = new SessionManager(new FileSessionStore(dir));
        Session reloaded = second.get("s1");

        assertNotSame(s1, reloaded);
        assertEquals("s1", reloaded.getSessionId());
        assertEquals("A", reloaded.getUserId());
        assertEquals(2, size(reloaded));
        assertEquals("第一句", reloaded.getMessages().get(0).getContent());
        assertEquals("第一句的回答", reloaded.getMessages().get(1).getContent());
        assertEquals("两句话的会话", reloaded.getContextSummary());
        assertEquals(s1.getTurnCount(), reloaded.getTurnCount());
        assertEquals(s1.getCreatedAt(), reloaded.getCreatedAt());
        assertTrue(Files.isRegularFile(Path.of(dir, "s1.json")), "应生成 s1.json");
    }

    @Test
    @DisplayName("T5 损坏的 JSON 文件被安全跳过，不抛异常")
    void t5_corruptedFileIsSkippedSafely() throws IOException {
        String dir = sessionDir();
        FileSessionStore store = new FileSessionStore(dir);

        Files.writeString(Path.of(dir, "broken.json"), "{ this is not json ");
        Files.writeString(Path.of(dir, "junk.json"), "not json at all");

        assertTrue(store.find("broken").isEmpty(), "损坏文件应视为不存在");
        assertTrue(store.find("junk").isEmpty());
        assertTrue(store.listByUser("A").isEmpty(), "扫描目录时不能因坏文件抛异常");

        Session created = store.getOrCreate("broken", "A");
        assertEquals("broken", created.getSessionId());
        assertEquals("A", created.getUserId());
        assertEquals(0, size(created));

        assertEquals(1, store.listByUser("A").size(), "junk.json 仍应被跳过");
    }

    @Test
    @DisplayName("T6 接续：追加 3 条消息 → 重新读取 → size==3 且 contextSummary 保持")
    void t6_continueAfterRestart() {
        String dir = sessionDir();

        SessionManager first = new SessionManager(new FileSessionStore(dir));
        first.getOrCreate("s1", "A");
        first.appendMessage("s1", Message.userInput("帮我记个待办：买牛奶"));
        first.appendMessage("s1", Message.toolCall(newToolCall("record_todo", Map.of("text", "买牛奶")), "trace-1"));
        first.appendMessage("s1", Message.toolResult("已记录待办：买牛奶", "trace-1"));
        Session s1 = first.get("s1");
        s1.setContextSummary("已记录待办：买牛奶");
        first.save(s1);

        SessionManager restarted = new SessionManager(new FileSessionStore(dir));
        Session reloaded = restarted.get("s1");

        assertEquals(3, size(reloaded));
        assertEquals("已记录待办：买牛奶", reloaded.getContextSummary());
        assertEquals(Role.USER, reloaded.getMessages().get(0).getRole());
        assertEquals(MessageType.USER_INPUT, reloaded.getMessages().get(0).getType());
        assertEquals(MessageType.TOOL_CALL, reloaded.getMessages().get(1).getType());
        assertNotNull(reloaded.getMessages().get(1).getToolCall());
        assertEquals("record_todo", reloaded.getMessages().get(1).getToolCall().getName());
        assertEquals("买牛奶", reloaded.getMessages().get(1).getToolCall().getArguments().get("text"));
        assertEquals("trace-1", reloaded.getMessages().get(1).getTraceId());
        assertEquals(MessageType.TOOL_RESULT, reloaded.getMessages().get(2).getType());

        restarted.appendMessage("s1", Message.userInput("再加一个待办：买鸡蛋"));
        assertEquals(4, size(restarted.get("s1")));

        SessionManager again = new SessionManager(new FileSessionStore(dir));
        assertEquals(4, size(again.get("s1")), "新追加的消息也必须已落盘");
    }
}