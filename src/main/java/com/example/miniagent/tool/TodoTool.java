package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 待办管理工具：action=add 新增，action=list 列出。
 * 这是唯一一个有状态的工具，用来验证「跨轮次记忆」与「多 session 隔离」。
 * 状态放在静态 Map 里：同一 JVM 内共享，进程重启即清空。
 */
public class TodoTool implements Tool {

    /** 分组键默认值：调用方没传 scopeKey 时用这个。 */
    private static final String DEFAULT_SCOPE = "default";

    /** key = scopeKey（分组），value = 该分组的待办列表。 */
    private static final Map<String, List<String>> STORE = new HashMap<>();

    @Override
    public String name() {
        return "todo";
    }

    @Override
    public String description() {
        return "管理待办事项：action 为 add 时新增，list 时列出";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> actionProp = new LinkedHashMap<>();
        actionProp.put("type", "string");
        actionProp.put("description", "操作类型：add 新增待办，list 列出待办");
        actionProp.put("enum", List.of("add", "list"));

        Map<String, Object> contentProp = new LinkedHashMap<>();
        contentProp.put("type", "string");
        contentProp.put("description", "待办内容，action=add 时必填");

        Map<String, Object> scopeKeyProp = new LinkedHashMap<>();
        scopeKeyProp.put("type", "string");
        scopeKeyProp.put("description", "待办分组键，留空为 default；按会话隔离时传 sessionId");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("action", actionProp);
        properties.put("content", contentProp);
        properties.put("scopeKey", scopeKeyProp);

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("action"));
        return schema;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) throws ToolException {
        long start = System.currentTimeMillis();

        String action = str(arguments, "action");
        if (action.isEmpty()) {
            throw new ToolException("参数 action 不能为空，可选值：add / list");
        }

        String scopeKey = str(arguments, "scopeKey");
        if (scopeKey.isEmpty()) {
            scopeKey = DEFAULT_SCOPE;
        }

        List<String> todos = STORE.computeIfAbsent(scopeKey, k -> new ArrayList<>());
        long latency = System.currentTimeMillis() - start;

        // ---- 新增 ----
        if ("add".equalsIgnoreCase(action)) {
            String content = str(arguments, "content");
            if (content.isEmpty()) {
                throw new ToolException("action=add 时 content 不能为空");
            }
            todos.add(content);
            return ToolResult.ok("已添加待办：" + content, latency);
        }

        // ---- 列出 ----
        if ("list".equalsIgnoreCase(action)) {
            if (todos.isEmpty()) {
                return ToolResult.ok("暂无待办", latency);
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < todos.size(); i++) {
                if (i > 0) {
                    sb.append("\n");
                }
                sb.append(i + 1).append(". ").append(todos.get(i));
            }
            return ToolResult.ok(sb.toString(), latency);
        }

        throw new ToolException("不支持的 action：" + action + "，仅支持 add / list");
    }

    /** 取参数并 trim，null 与空白统一返回 ""。 */
    private static String str(Map<String, Object> arguments, String key) {
        Object value = (arguments == null) ? null : arguments.get(key);
        return (value == null) ? "" : String.valueOf(value).trim();
    }

}