package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;

import java.util.Map;

/**
 * 工具统一契约。
 * 每个工具必须自报：名称、自然语言描述、参数 Schema，
 * 这三样会被 ToolRegistry 汇总成 JSON 交给 LLM，由 LLM 决定调用哪个工具、传什么参数。
 */
public interface Tool {

    /** 工具名称，全局唯一，LLM 通过它指定要调用的工具。 */
    String name();

    /** 工具用途的自然语言描述，LLM 据此判断何时该用这个工具。 */
    String description();

    /** JSON-Schema 风格的对象描述，形如 {"type":"object","properties":{...},"required":[...]}。 */
    Map<String, Object> parametersSchema();

    /**
     * 执行工具逻辑。
     *
     * @param arguments LLM 给出的参数表，key 与 parametersSchema 中的属性名对应
     * @return 统一结果对象，成功用 ToolResult.ok，失败用 ToolResult.fail
     * @throws ToolException 参数非法、表达式错误等可预期的业务异常
     */
    ToolResult execute(Map<String, Object> arguments) throws ToolException;
}