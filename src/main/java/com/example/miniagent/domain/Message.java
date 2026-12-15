// 文件：src/main/java/com/example/miniagent/domain/Message.java
package com.example.miniagent.domain;

import java.util.UUID;

/**
 * 会话中的一条消息：说话方(role) + 类型(type) + 内容(content)。
 * 工具相关消息额外携带 toolCall 与 traceId，用于串联 trace 日志。
 */
public class Message {

    private String id;
    private Role role;
    private MessageType type;
    private String content;
    private ToolCall toolCall;
    private String traceId;
    private long timestamp;

    /** 无参构造：供 Jackson 反序列化使用。 */
    public Message() {
    }

    /** 全参构造。 */
    public Message(String id, Role role, MessageType type, String content,
                   ToolCall toolCall, String traceId, long timestamp) {
        this.id = id;
        this.role = role;
        this.type = type;
        this.content = content;
        this.toolCall = toolCall;
        this.traceId = traceId;
        this.timestamp = timestamp;
    }

    // ==================== 静态工厂 ====================

    /** 用户输入消息。 */
    public static Message userInput(String content) {
        return new Message(newId(), Role.USER, MessageType.USER_INPUT,
                content, null, null, System.currentTimeMillis());
    }

    /** 助手纯文本消息（可直接展示给用户）。 */
    public static Message assistantText(String content) {
        return new Message(newId(), Role.ASSISTANT, MessageType.FINAL_ANSWER,
                content, null, null, System.currentTimeMillis());
    }

    /** 助手思考过程（不直接展示给用户，供上下文与调试使用）。 */
    public static Message thought(String content) {
        return new Message(newId(), Role.ASSISTANT, MessageType.THOUGHT,
                content, null, null, System.currentTimeMillis());
    }

    /** 助手发起的一次工具调用；content 冗余存一份工具名，便于日志阅读。 */
    public static Message toolCall(ToolCall call, String traceId) {
        String text = (call == null) ? null : call.getName();
        return new Message(newId(), Role.ASSISTANT, MessageType.TOOL_CALL,
                text, call, traceId, System.currentTimeMillis());
    }

    /** 工具执行结果消息。 */
    public static Message toolResult(String content, String traceId) {
        return new Message(newId(), Role.TOOL, MessageType.TOOL_RESULT,
                content, null, traceId, System.currentTimeMillis());
    }

    /** 本轮对话的最终答案。 */
    public static Message finalAnswer(String content) {
        return new Message(newId(), Role.ASSISTANT, MessageType.FINAL_ANSWER,
                content, null, null, System.currentTimeMillis());
    }

    /** 生成消息主键。 */
    private static String newId() {
        return UUID.randomUUID().toString();
    }

    // ==================== getter / setter ====================

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Role getRole() {
        return role;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public MessageType getType() {
        return type;
    }

    public void setType(MessageType type) {
        this.type = type;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public ToolCall getToolCall() {
        return toolCall;
    }

    public void setToolCall(ToolCall toolCall) {
        this.toolCall = toolCall;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    @Override
    public String toString() {
        return "Message{id='" + id + "', role=" + role + ", type=" + type
                + ", content='" + content + "', toolCall=" + toolCall
                + ", traceId='" + traceId + "', timestamp=" + timestamp + '}';
    }
}