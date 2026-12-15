package com.example.miniagent.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 工具注册表：负责登记工具、按名查找、导出给 LLM 的 JSON 清单。
 * 内部用 LinkedHashMap，保证清单顺序 = 注册顺序，便于调试与输出稳定。
 */
public class ToolRegistry {

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 注册一个工具。名称取 tool.name()，为空或重复直接抛 IllegalArgumentException（属于编程错误，不该被静默吞掉）。
     */
    public void register(Tool tool) {
        if (tool == null) {
            throw new IllegalArgumentException("要注册的工具不能为 null");
        }
        String name = tool.name();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("工具名称不能为空：" + tool.getClass().getName());
        }
        if (tools.containsKey(name)) {
            throw new IllegalArgumentException("工具名称重复：" + name);
        }
        tools.put(name, tool);
    }

    /** 按名查找，未注册返回 Optional.empty()。 */
    public Optional<Tool> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(tools.get(name));
    }

    /** 按注册顺序返回只读清单。 */
    public List<ToolSpec> listSpecs() {
        List<ToolSpec> specs = new ArrayList<>(tools.size());
        for (Tool tool : tools.values()) {
            specs.add(new ToolSpec(tool.name(), tool.description(), tool.parametersSchema(), tool));
        }
        return Collections.unmodifiableList(specs);
    }

    /**
     * 导出给 LLM 的工具清单 JSON，形如：
     * [{"name":"calculator","description":"...","parameters":{"type":"object","properties":{...},"required":[...]}}]
     */
    public String toLlmSchemaJson() {
        List<Map<String, Object>> schemaList = new ArrayList<>(tools.size());
        for (Tool tool : tools.values()) {
            ToolSpec spec = new ToolSpec(tool.name(), tool.description(), tool.parametersSchema(), tool);
            schemaList.add(spec.toLlmFunctionSchema());
        }
        try {
            return objectMapper.writeValueAsString(schemaList);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("工具 Schema 序列化失败，请检查 parametersSchema 是否为可序列化结构", e);
        }
    }

    /** 按注册顺序返回全部工具名。 */
    public List<String> toolNames() {
        return new ArrayList<>(tools.keySet());
    }

    /** 当前已注册工具数量（测试与调试用）。 */
    public int size() {
        return tools.size();
    }
}