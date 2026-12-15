// 文件：src/main/java/com/example/miniagent/domain/Role.java
package com.example.miniagent.domain;

/**
 * 消息的说话方。
 */
public enum Role {
    /** 用户 */
    USER,
    /** Agent（大模型侧） */
    ASSISTANT,
    /** 工具侧 */
    TOOL
}