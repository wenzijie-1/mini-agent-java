package com.example.miniagent.llm;

/**
 * LLM 调用与解析相关的统一异常。
 * 继承 RuntimeException：本步不强制上层 try/catch，便于教学时聚焦主流程。
 */
public class LlmException extends RuntimeException {

    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}