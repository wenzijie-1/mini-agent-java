// 文件：src/main/java/com/example/miniagent/domain/ToolCall.java
package com.example.miniagent.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次工具调用请求：工具名 + 参数键值对。
 */
public class ToolCall {

    private String name;
    private Map<String, Object> arguments = new LinkedHashMap<>();

    /** 无参构造：供 Jackson 反序列化使用。 */
    public ToolCall() {
    }

    /** 全参构造。 */
    public ToolCall(String name, Map<String, Object> arguments) {
        this.name = name;
        this.arguments = arguments;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Map<String, Object> getArguments() {
        return arguments;
    }

    public void setArguments(Map<String, Object> arguments) {
        this.arguments = arguments;
    }

    @Override
    public String toString() {
        return "ToolCall{name='" + name + "', arguments=" + arguments + '}';
    }
}