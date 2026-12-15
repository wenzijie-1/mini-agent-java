// 文件：src/main/java/com/example/miniagent/domain/Session.java
package com.example.miniagent.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * 一个会话（一个窗口 = 一个 session）。
 * messages 是完整历史，contextSummary 是压缩后的摘要，turnCount 是已进行的轮次。
 */
public class Session {

    private String sessionId;
    private String userId;
    private List<Message> messages = new ArrayList<>();
    private String contextSummary;
    private int turnCount;
    private long createdAt;

    /** 无参构造：供 Jackson 反序列化使用。 */
    public Session() {
    }

    /** 全参构造。 */
    public Session(String sessionId, String userId, List<Message> messages,
                   String contextSummary, int turnCount, long createdAt) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.messages = messages;
        this.contextSummary = contextSummary;
        this.turnCount = turnCount;
        this.createdAt = createdAt;
    }

    /** 追加一条消息（懒初始化，避免 messages 为 null 时抛 NPE）。 */
    public void addMessage(Message m) {
        if (this.messages == null) {
            this.messages = new ArrayList<>();
        }
        this.messages.add(m);
    }

    // ==================== getter / setter ====================

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public List<Message> getMessages() {
        return messages;
    }

    public void setMessages(List<Message> messages) {
        this.messages = messages;
    }

    public String getContextSummary() {
        return contextSummary;
    }

    public void setContextSummary(String contextSummary) {
        this.contextSummary = contextSummary;
    }

    public int getTurnCount() {
        return turnCount;
    }

    public void setTurnCount(int turnCount) {
        this.turnCount = turnCount;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public String toString() {
        int size = (messages == null) ? 0 : messages.size();
        return "Session{sessionId='" + sessionId + "', userId='" + userId
                + "', messages=" + size + " 条, contextSummary='"
                + (contextSummary == null ? "" : (contextSummary.length() > 30
                                                  ? contextSummary.substring(0, 30) + "..." : contextSummary))
                + "', turnCount=" + turnCount + ", createdAt=" + createdAt + '}';
    }
}