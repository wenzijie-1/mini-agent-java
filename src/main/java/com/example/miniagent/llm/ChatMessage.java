package com.example.miniagent.llm;

import java.util.Objects;

/**
 * 一条对话消息。role 取值 system / user / assistant / tool。
 * 纯 POJO，不依赖任何框架。
 */
public class ChatMessage {

    private String role;
    private String content;

    /** 无参构造（Jackson 反序列化 / 手写赋值用）。 */
    public ChatMessage() {
    }

    /** 全参构造。 */
    public ChatMessage(String role, String content) {
        this.role = role;
        this.content = content;
    }

    // ==================== 便捷静态工厂 ====================

    public static ChatMessage system(String content) {
        return new ChatMessage("system", content);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage("user", content);
    }

    public static ChatMessage assistant(String content) {
        return new ChatMessage("assistant", content);
    }

    public static ChatMessage tool(String content) {
        return new ChatMessage("tool", content);
    }

    // ==================== getter / setter ====================

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    // ==================== 常用方法 ====================

    @Override
    public String toString() {
        return "ChatMessage{role='" + role + "', content='" + content + "'}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ChatMessage)) {
            return false;
        }
        ChatMessage that = (ChatMessage) o;
        return Objects.equals(role, that.role) && Objects.equals(content, that.content);
    }

    @Override
    public int hashCode() {
        return Objects.hash(role, content);
    }
}