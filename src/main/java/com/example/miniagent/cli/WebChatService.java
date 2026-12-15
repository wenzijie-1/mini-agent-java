package com.example.miniagent.cli;

import com.example.miniagent.domain.TraceRecord;

import java.util.List;

/**
 * Web 层与 Agent 内核之间的最小契约。
 * 只有三个能力：跑一轮对话、列出工具、查该会话的 trace。
 */
public interface WebChatService {

    /**
     * 跑一轮对话。
     * sessionId 不存在时由 SessionManager 自动建档，因此前端只要造一个 id 就等于开了一个新窗口。
     */
    String chat(String sessionId, String input);

    /** 当前注册表里的工具清单（name / description / parametersSchema）。 */
    List<ToolInfo> tools();

    /** 该会话的 trace 记录；v1 先返回空列表。 */
    List<TraceRecord> trace(String sessionId);

    /** 工具的展示用结构，getter 名即前端 JSON 字段名。 */
    final class ToolInfo {

        private final String name;
        private final String description;
        private final Object schema;

        public ToolInfo(String name, String description, Object schema) {
            this.name = name;
            this.description = description;
            this.schema = schema;
        }

        public String getName() {
            return name;
        }

        public String getDescription() {
            return description;
        }

        public Object getSchema() {
            return schema;
        }
    }
}