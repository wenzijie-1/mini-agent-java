package com.example.miniagent.session;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 会话管理器：对上（runtime / cli）暴露稳定 API，对下只依赖 SessionStore。
 *
 * <p>关键行为：
 * <ul>
 *   <li>appendMessage 一定 addMessage + save，保证“消息写进内存的同时落盘”，从而可接续；</li>
 *   <li>get 对不存在的会话抛 IllegalArgumentException，不返回 null；</li>
 *   <li>createSession 生成 UUID 形式的 sessionId，一个窗口一个会话。</li>
 * </ul>
 */
public class SessionManager {

    private static final Logger log = LoggerFactory.getLogger(SessionManager.class);

    private final SessionStore store;

    public SessionManager(SessionStore store) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
    }

    public Session getOrCreate(String sessionId, String userId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        Session session = store.getOrCreate(sessionId, userId);
        log.debug("getOrCreate -> sessionId={}, userId={}, messages={}",
                session.getSessionId(), session.getUserId(), messageCount(session));
        return session;
    }

    public Session get(String sessionId) {
        return store.find(sessionId)
                .orElseThrow(() -> new IllegalArgumentException("会话不存在: " + sessionId));
    }

    public void appendMessage(String sessionId, Message message) {
        Objects.requireNonNull(message, "message 不能为空");
        Session session = get(sessionId);
        session.addMessage(message);
        store.save(session);
        // 这里不打印 message 的字段，避免依赖 Message 的访问方式
        log.debug("appendMessage -> sessionId={}, messages={}", sessionId, messageCount(session));
    }

    public void save(Session session) {
        store.save(session);
    }

    public List<Session> listByUser(String userId) {
        return store.listByUser(userId);
    }

    /**
     * 创建一个新会话（UUID 形式 sessionId），返回创建好的对象。
     */
    public Session createSession(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        String sessionId = UUID.randomUUID().toString();
        Session session = store.getOrCreate(sessionId, userId);
        store.save(session);
        log.info("创建会话: sessionId={}, userId={}", sessionId, userId);
        return session;
    }

    private int messageCount(Session session) {
        return session.getMessages() == null ? 0 : session.getMessages().size();
    }
}