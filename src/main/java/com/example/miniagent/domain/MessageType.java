// 文件：src/main/java/com/example/miniagent/domain/MessageType.java
package com.example.miniagent.domain;

/**
 * 消息类型，对应 LLM 输出协议里的三类内容：THOUGHT / TOOL_CALL / FINAL_ANSWER。
 */
public enum MessageType {
    /** 用户输入 */
    USER_INPUT,
    /** 思考过程 */
    THOUGHT,
    /** 工具调用请求 */
    TOOL_CALL,
    /** 工具执行结果 */
    TOOL_RESULT,
    /** 最终答案 */
    FINAL_ANSWER
}