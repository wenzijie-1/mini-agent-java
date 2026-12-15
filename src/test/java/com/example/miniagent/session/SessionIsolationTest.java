package com.example.miniagent.session;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import com.example.miniagent.testsupport.TestAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC5 Session 隔离与接续")
class SessionIsolationTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("同 userId 的两个 session 消息互不可见")
    void two_sessions_under_same_user_are_isolated() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        // ★ getOrCreate(sessionId, userId) —— sessionId 在前
        Session s1 = sessions.getOrCreate("s1", "A");
        Session s2 = sessions.getOrCreate("s2", "A");

        assertNotEquals(TestAccess.sessionIdOf(s1), TestAccess.sessionIdOf(s2));

        sessions.appendMessage("s1", Message.userInput("窗口1 的输入"));
        sessions.appendMessage("s2", Message.userInput("窗口2 的输入"));

        assertEquals(1, s1.getMessages().size(), "窗口1 应只有自己 1 条消息");
        assertEquals(1, s2.getMessages().size(), "窗口2 应只有自己 1 条消息");
        assertEquals("窗口1 的输入", s1.getMessages().get(0).getContent());
        assertEquals("窗口2 的输入", s2.getMessages().get(0).getContent());
        assertTrue(TestAccess.messagesText(s1).contains("窗口1 的输入"));
        assertTrue(!TestAccess.messagesText(s1).contains("窗口2 的输入"),
                "窗口1 不应看到窗口2 的消息");
    }

    @Test
    @DisplayName("listByUser(\"A\") 列出同一用户的 2 个会话")
    void list_by_user_returns_two_sessions() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        Session s1 = sessions.getOrCreate("s1", "A");
        Session s2 = sessions.getOrCreate("s2", "A");

        List<Session> all = sessions.listByUser("A");
        assertNotNull(all);
        assertEquals(2, all.size(), "用户 A 应有 2 个会话，实际：" + all.size());

        assertTrue(s1.getCreatedAt() > 0, "createdAt 应是有效时间戳");
        assertTrue(s2.getCreatedAt() > 0, "createdAt 应是有效时间戳");
    }

    @Test
    @DisplayName("getOrCreate 同一 sessionId 两次返回同一对象（内存实现）")
    void get_or_create_is_idempotent() {
        SessionManager sessions = new SessionManager(new InMemorySessionStore());
        Session first = sessions.getOrCreate("s1", "A");
        Session second = sessions.getOrCreate("s1", "A");
        assertSame(first, second, "同 sessionId 应返回同一对象，否则会话会丢失历史");

        sessions.appendMessage("s1", Message.userInput("第一次"));
        assertEquals(1, second.getMessages().size(), "同一对象应能看到追加的消息");
    }

    @Test
    @DisplayName("FileSessionStore 落盘后重新打开仍能读回消息（接续）")
    void file_store_persists_and_reloads() {
        String dir = tempDir.toString();

        SessionStore store1 = new FileSessionStore(dir);
        SessionManager manager1 = new SessionManager(store1);
        Session s = store1.getOrCreate("s1", "A");
        manager1.appendMessage("s1", Message.userInput("第一条"));
        manager1.appendMessage("s1", Message.userInput("第二条"));
        manager1.appendMessage("s1", Message.userInput("第三条"));
        manager1.save(s);

        // 模拟“重启进程”：重新 new 一个 store 读同一个目录
        SessionStore store2 = new FileSessionStore(dir);
        Optional<Session> reloaded = store2.find("s1");
        assertTrue(reloaded.isPresent(), "重新打开存储后应能读到 s1（接续失败）");

        List<Message> messages = reloaded.get().getMessages();
        assertNotNull(messages);
        assertEquals(3, messages.size(), "应读回 3 条消息，实际：" + messages.size());
        assertEquals("第三条", messages.get(2).getContent());
        assertEquals("A", TestAccess.userIdOf(reloaded.get()));

        List<Session> byUser = store2.listByUser("A");
        assertEquals(1, byUser.size(), "按 userId 应能查到 s1");
    }
}