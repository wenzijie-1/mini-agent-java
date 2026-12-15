package com.example.miniagent.tool;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工具清单条目：把 Tool 的元信息（名称/描述/Schema）与实例本身绑在一起。
 * ToolRegistry.toLlmSchemaJson() 就是遍历这些条目拼 JSON。
 */
public class ToolSpec {

    public final String name;
    public final String description;
    public final Map<String, Object> parametersSchema;
    public final Tool tool;

    public ToolSpec(String name, String description, Map<String, Object> parametersSchema, Tool tool) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("工具名称不能为空");
        }
        if (tool == null) {
            throw new IllegalArgumentException("工具实例不能为空：" + name);
        }
        this.name = name;
        this.description = description == null ? "" : description;
        this.parametersSchema = parametersSchema == null ? emptyObjectSchema() : parametersSchema;
        this.tool = tool;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public Map<String, Object> getParametersSchema() {
        return parametersSchema;
    }

    public Tool getTool() {
        return tool;
    }

    /** 转成交给 LLM 的函数声明形式：{"name":..,"description":..,"parameters":..}。 */
    public Map<String, Object> toLlmFunctionSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("name", name);
        schema.put("description", description);
        schema.put("parameters", parametersSchema);
        return schema;
    }

    private static Map<String, Object> emptyObjectSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<String, Object>());
        schema.put("required", java.util.List.of());
        return schema;
    }

    @Override
    public String toString() {
        return "ToolSpec{" + name + "}";
    }
}