package com.example.miniagent.llm;

/**
 * 约束模型输出的 system prompt 模板常量类。
 * 约定：调用方不要再自己往 system 消息里拼工具清单，工具清单统一由 LlmClient 注入。
 */
public final class SystemPrompt {

    private SystemPrompt() {
    }

    /** 输出协议说明部分（不含工具清单）。注意：本段内不要出现 % 字符，否则 String.format 会报错。 */
    public static final String OUTPUT_CONTRACT = """
            你是一个「最小可用 Agent」的决策核心。你的任务：阅读对话上下文与可用工具清单，然后严格按下面的 JSON 协议输出下一步动作。

            【输出协议】
            1. 每次只输出一行 JSON，不要输出 Markdown 代码围栏（不要出现三个反引号包裹），不要输出任何解释性文字。
            2. JSON 结构固定为：
               {"thought":"思考过程","tool_call":{"name":"工具名","arguments":{}},"final_answer":null}
            3. 需要调用工具时：填写 tool_call，且 final_answer 必须为 null。
            4. 不需要工具、可以直接回答时：tool_call 必须为 null，final_answer 填写最终回答内容。
            5. 一次只允许调用一个工具，禁止一次返回多个 tool_call。
            6. 只能从下面的工具清单中选择工具，禁止发明清单之外的任何工具名。
            7. tool_call.arguments 必须是 JSON 对象，字段名与类型必须符合该工具的参数 Schema；该工具没有参数时给空对象 {}。
            8. thought 用一句话说明判断依据，不要把思考内容混进 final_answer。
            9. 不要输出 markdown、注释、多余空格以外的任何内容。
            """;

    /** 完整模板：输出格式说明（在前） + 工具清单（在后，由 %s 占位）。 */
    public static final String TEMPLATE = OUTPUT_CONTRACT
            + "\n\n【可用工具清单（JSON Schema，toolsSchemaJson）】\n%s";

    /** 仅注入工具清单（无业务 system 内容时使用）。 */
    public static String render(String toolsSchemaJson) {
        String tools = (toolsSchemaJson == null || toolsSchemaJson.isBlank()) ? "[]" : toolsSchemaJson;
        return String.format(TEMPLATE, tools);
    }

    /**
     * 业务侧已有 system 内容时使用：业务内容在前，输出格式说明与工具清单拼在其后。
     */
    public static String render(String existingSystemContent, String toolsSchemaJson) {
        if (existingSystemContent == null || existingSystemContent.isBlank()) {
            return render(toolsSchemaJson);
        }
        return existingSystemContent.trim() + "\n\n" + render(toolsSchemaJson);
    }
}