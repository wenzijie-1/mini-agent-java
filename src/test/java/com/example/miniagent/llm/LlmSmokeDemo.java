package com.example.miniagent.llm;

import com.example.miniagent.domain.AgentConfig;

import java.util.List;

/**
 * 临时冒烟脚本：手工跑一次 parse，并演示 MockLlmClient 与真实客户端。
 */
public class LlmSmokeDemo {

    /** 一段示例工具清单，语义上等价于 ToolRegistry#toLlmSchemaJson() 的输出。 */
    private static final String TOOLS_SCHEMA_JSON =
            "[{\"name\":\"get_weather\",\"description\":\"查询某个城市的天气\","
                    + "\"parameters\":{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\","
                    + "\"description\":\"城市名，如 北京\"}},\"required\":[\"city\"]}}]";

    public static void main(String[] args) {
        OutputParser parser = new OutputParser();

        System.out.println("=== 1) 直接手工 parse 一段带围栏的输出 ===");
        String rawWithFence = "```json\n"
                + "{\"thought\":\"需要查天气\",\"tool_call\":{\"name\":\"get_weather\",\"arguments\":{\"city\":\"北京\"}},\"final_answer\":null}\n"
                + "```";
        LlmResponse resp1 = parser.parse(rawWithFence);
        printResponse(resp1);

        System.out.println();
        System.out.println("=== 2) MockLlmClient + OutputParser 串起来跑两轮 ===");
        MockLlmClient mock = MockLlmClient.scripted(
                "{\"thought\":\"寒暄，直接回答\",\"tool_call\":null,\"final_answer\":\"你好，我是最小 Agent。\"}",
                "{\"thought\":\"要查天气\",\"tool_call\":{\"name\":\"get_weather\",\"arguments\":{\"city\":\"上海\"}},\"final_answer\":null}"
        );

        List<ChatMessage> messages = List.of(
                ChatMessage.system("你是一个最小可用 Agent。"),
                ChatMessage.user("你好")
        );

        String out1 = mock.chat(messages, TOOLS_SCHEMA_JSON);
        System.out.println("第 1 次原始输出: " + out1);
        printResponse(parser.parse(out1));

        messages = List.of(
                ChatMessage.system("你是一个最小可用 Agent。"),
                ChatMessage.user("上海天气怎么样？")
        );
        String out2 = mock.chat(messages, TOOLS_SCHEMA_JSON);
        System.out.println("第 2 次原始输出: " + out2);
        printResponse(parser.parse(out2));

        System.out.println("chat 被调用次数 = " + mock.invocationCount());
        System.out.println("第 1 次收到的角色序列 = " + roles(mock.receivedCall(0)));
        System.out.println("hasToolCall(第 1 次输出) = " + parser.hasToolCall(out1));
        System.out.println("hasToolCall(第 2 次输出) = " + parser.hasToolCall(out2));

        System.out.println();
        System.out.println("=== 3) 真实调用 OpenAiLlmClient（需要环境变量，可选） ===");
        String apiKey = System.getenv("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            System.out.println("未设置 OPENAI_API_KEY，跳过真实调用。");
            return;
        }

        AgentConfig cfg = new AgentConfig();
        cfg.setBaseUrl(System.getenv().getOrDefault("OPENAI_BASE_URL", "https://api.openai.com"));
        cfg.setApiKey(apiKey);
        cfg.setModel(System.getenv().getOrDefault("OPENAI_MODEL", "gpt-4o-mini"));
        cfg.setRetryCount(2);
        cfg.setTimeoutSeconds(60);

        LlmClient client = new OpenAiLlmClient(cfg);
        String realRaw = client.chat(
                List.of(ChatMessage.system("你是一个最小可用 Agent。"), ChatMessage.user("上海天气怎么样？")),
                TOOLS_SCHEMA_JSON);
        System.out.println("真实 LLM 原始输出: " + realRaw);
        printResponse(parser.parse(realRaw));
    }

    private static void printResponse(LlmResponse resp) {
        System.out.println("  thought      = " + resp.getThought());
        System.out.println("  toolCall      = " + (resp.getToolCall() == null
                ? "null"
                : resp.getToolCall().getName() + " " + resp.getToolCall().getArguments()));
        System.out.println("  finalAnswer   = " + resp.getFinalAnswer());
    }

    private static String roles(List<ChatMessage> messages) {
        StringBuilder sb = new StringBuilder();
        for (ChatMessage message : messages) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(message.getRole());
        }
        return sb.toString();
    }
}