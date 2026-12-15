package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待办管理工具（带状态记忆，用于验证多轮对话与 session 隔离）。
 * 状态放在静态 Map 中：同一 JVM 内所有实例共享状态，重启进程即清空。
 * 分组键 scopeKey 预留：Step 5 由运行时按 sessionId 注入，本步默认 "default"。
 */
public class TodoTool implements Tool {

    private static final String DEFAULT_SCOPE = "default";

    /** key = scopeKey（分组），value = 该分组的待办列表。 */
    private static final Map<String, List<String>> STORE = new ConcurrentHashMap<>();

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
        // ---- 属性：action（必填，枚举） ----
        Map<String, Object> actionProp = new LinkedHashMap<>();
        actionProp.put("type", "string");
        actionProp.put("description", "操作类型：add 新增待办，list 列出待办");
        actionProp.put("enum", List.of("add", "list"));

        // ---- 属性：content（add 时必填） ----
        Map<String, Object> contentProp = new LinkedHashMap<>();
        contentProp.put("type", "string");
        contentProp.put("description", "待办内容，action=add 时必填");

        // ---- 属性：scopeKey（可选，默认 default） ----
        Map<String, Object> scopeKeyProp = new LinkedHashMap<>();
        scopeKeyProp.put("type", "string");
        scopeKeyProp.put("description", "待办分组键（预留按 session 隔离），默认 default");
        scopeKeyProp.put("default", DEFAULT_SCOPE);

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("action", actionProp);
        properties.put("content", contentProp);
        properties.put("scopeKey", scopeKeyProp);

        // ---- 顶层 Schema ----
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("action"));
        return schema;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) throws ToolException {
        long start = System.currentTimeMillis();

        Object rawAction = (arguments == null) ? null : arguments.get("action");
        String action = (rawAction == null) ? "" : String.valueOf(rawAction).trim().toLowerCase(Locale.ROOT);
        if (action.isEmpty()) {
            throw new ToolException("参数 action 不能为空，可选值：add / list");
        }

        String scopeKey = resolveScopeKey(arguments);
        List<String> todos = STORE.computeIfAbsent(scopeKey,
                k -> Collections.synchronizedList(new ArrayList<>()));

        long latency = System.currentTimeMillis() - start;

        if ("add".equals(action)) {
            Object rawContent = (arguments == null) ? null : arguments.get("content");
            String content = (rawContent == null) ? "" : String.valueOf(rawContent).trim();
            if (content.isEmpty()) {
                throw new ToolException("action=add 时 content 不能为空");
            }
            todos.add(content);
            return ToolResult.ok("已添加待办：" + content, latency);
        }

        if ("list".equals(action)) {
            synchronized (todos) {
                if (todos.isEmpty()) {
                    return ToolResult.ok("暂无待办", latency);
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < todos.size(); i++) {
                    if (i > 0) {
                        sb.append(System.lineSeparator());
                    }
                    sb.append(i + 1).append(". ").append(todos.get(i));
                }
                return ToolResult.ok(sb.toString(), latency);
            }
        }

        throw new ToolException("不支持的 action：" + action + "，仅支持 add / list");
    }

    private String resolveScopeKey(Map<String, Object> arguments) {
        Object raw = (arguments == null) ? null : arguments.get("scopeKey");
        if (raw == null) {
            return DEFAULT_SCOPE;
        }
        String scopeKey = String.valueOf(raw).trim();
        return scopeKey.isEmpty() ? DEFAULT_SCOPE : scopeKey;
    }

    /** 仅用于测试/演示：清空所有分组下的待办。 */
    public static void clear() {
        STORE.clear();
    }
}