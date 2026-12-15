package com.example.miniagent.session;

import com.example.miniagent.domain.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 内存会话存储，线程安全。
 *
 * <p>关键行为约束：
 * <ul>
 *   <li>底层 ConcurrentHashMap，getOrCreate 用 get + putIfAbsent，保证同一 sessionId 多次调用返回同一实例；</li>
 *   <li>每个会话通过全参构造创建，messages 是各自新建的 ArrayList，窗口之间物理隔离；</li>
 *   <li>domain.Session 的字段是 private，统一走 getter/setter，不直接点字段。</li>
 * </ul>
 */
public class InMemorySessionStore implements SessionStore {

    private static final Logger log = LoggerFactory.getLogger(InMemorySessionStore.class);

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public Session getOrCreate(String sessionId, String userId) {
        Objects.requireNonNull(sessionId, "sessionId 不能为空");
        Objects.requireNonNull(userId, "userId 不能为空");

        Session existing = sessions.get(sessionId);
        if (existing != null) {
            return existing;
        }

        Session created = newSession(sessionId, userId);
        Session previous = sessions.putIfAbsent(sessionId, created);
        if (previous != null) {
            // 并发下别的线程先创建成功：返回先创建的那个，保证同一 sessionId 只有一个实例
            return previous;
        }
        log.debug("创建内存会话: sessionId={}, userId={}", sessionId, userId);
        return created;
    }

    @Override
    public Optional<Session> find(String sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessions.get(sessionId));
    }

    @Override
    public void save(Session session) {
        Objects.requireNonNull(session, "session 不能为空");
        String sessionId = session.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session.sessionId 不能为空");
        }
        sessions.put(sessionId, session);
    }

    @Override
    public List<Session> listByUser(String userId) {
        return sessions.values().stream()
                .filter(s -> Objects.equals(s.getUserId(), userId))
                .sorted(Comparator.comparingLong(Session::getCreatedAt))
                .collect(Collectors.toList());
    }

    /**
     * 用 Session 的全参构造创建：messages 一定是每个会话独有的新 List，避免物理共享。
     */
    private Session newSession(String sessionId, String userId) {
        return new Session(sessionId, userId, new ArrayList<>(), "", 0, System.currentTimeMillis());
    }
}