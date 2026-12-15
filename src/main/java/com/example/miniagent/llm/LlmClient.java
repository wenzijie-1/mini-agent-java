package com.example.miniagent.llm;

import java.util.List;

/**
 * LLM 客户端契约（签名固定，不得修改）。
 *
 * @param messages        对话上下文，role 为 system / user / assistant / tool
 * @param toolsSchemaJson 工具清单 JSON Schema（来自 ToolRegistry#toLlmSchemaJson）
 * @return LLM 返回的原始字符串（按【约定 C】应为一行 JSON）
 * @throws LlmException 网络异常、非 200、响应结构异常时抛出
 */
public interface LlmClient {

    String chat(List<ChatMessage> messages, String toolsSchemaJson) throws LlmException;
}