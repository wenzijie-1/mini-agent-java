package com.example.miniagent.llm;

import com.example.miniagent.domain.ToolCall;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把 LLM 返回的原始文本解析为 {@link LlmResponse}。
 * 流程：去空白 / 剥围栏（a） → 截取 JSON 子串（b） → 解析（失败则修复重试，c） → 逻辑校验（e/f/g）。
 */
public class OutputParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 异常信息里 raw 的截断长度。 */
    private static final int PREVIEW_LEN = 200;

    /**
     * 主入口：解析 LLM 输出。
     *
     * @param raw LLM 返回的原始字符串
     * @return 解析结果（thought / toolCall / finalAnswer）
     * @throws LlmException 完全无法解析时抛出
     */
    public LlmResponse parse(String raw) {
        // 约定 g 兜底时要用的「整段 raw」
        String original = raw == null ? "" : raw.trim();

        // a. 去首尾空白，并剥离 ```json / ``` 围栏
        String cleaned = stripFence(original);

        // b. 若含多余文本，截取「第一个 { 到最后一个 }」
        String json = extractJsonSubstring(cleaned);

        // c. 先直接解析；失败则修复（单引号、尾随逗号）后再解析一次；仍失败抛 LlmException
        JsonNode node = parseJsonWithRepair(json, original);

        // ==================== 结果提取 ====================

        String thought = textOf(node.get("thought"));
        if (thought == null) {
            thought = "";
        }

        // tool_call 提取（约定 e）
        ToolCall toolCall = null;
        JsonNode toolCallNode = node.get("tool_call");
        if (toolCallNode != null && toolCallNode.isObject()) {
            String name = textOf(toolCallNode.get("name"));
            if (name != null && !name.isBlank()) {
                // arguments 缺失 / 为 null / 不是对象 → 空 Map
                Map<String, Object> arguments = new LinkedHashMap<>();
                JsonNode argumentsNode = toolCallNode.get("arguments");
                if (argumentsNode != null && argumentsNode.isObject()) {
                    arguments = MAPPER.convertValue(argumentsNode,
                            new TypeReference<LinkedHashMap<String, Object>>() {
                            });
                    if (arguments == null) {
                        arguments = new LinkedHashMap<>();
                    }
                }
                toolCall = new ToolCall(name.trim(), arguments);
            }
            // name 为空或缺失：视为「没有工具调用」，toolCall 保持 null（约定 e）
        }

        String finalAnswer = textOf(node.get("final_answer"));

        if (toolCall != null) {
            // 约定 f：tool_call 与 final_answer 同时存在时，以 tool_call 优先。
            // 行为说明：被忽略的 final_answer 不丢弃，而是以「……（模型同时给出了最终答案，已被工具调用覆盖）：xxx」
            // 的形式追加进 thought（thought 为空时直接作为 thought），并把 finalAnswer 置为 null，
            // 这样上层循环只需看 toolCall != null 即可决策，同时不丢失模型文本。
            if (finalAnswer != null && !finalAnswer.isBlank()) {
                String note = "（模型同时给出了最终答案，已被工具调用覆盖）：" + finalAnswer;
                thought = thought.isBlank() ? note : thought + note;
            }
            finalAnswer = null;
        } else if (finalAnswer == null || finalAnswer.isBlank()) {
            // 约定 g：既没有 tool_call 也没有有效 final_answer → 把整段 raw 当作 finalAnswer 兜底返回
            finalAnswer = original;
        }

        return new LlmResponse(thought, toolCall, finalAnswer);
    }

    /** 便捷方法：判断这段输出是否包含有效工具调用（无法解析时返回 false）。 */
    public boolean hasToolCall(String raw) {
        try {
            return parse(raw).getToolCall() != null;
        } catch (LlmException e) {
            return false;
        }
    }

    // ==================== a. 剥围栏 ====================

    private String stripFence(String text) {
        String s = text.trim();
        if (s.startsWith("```")) {
            // 去掉首行的 ```json / ```，允许围栏后紧跟换行或空格
            s = s.replaceFirst("^```[A-Za-z0-9_-]*\\s*", "").trim();
        }
        if (s.endsWith("```")) {
            // 去掉结束围栏
            s = s.substring(0, s.length() - 3).trim();
        }
        return s;
    }

    // ==================== b. 截取 JSON 子串 ====================

    private String extractJsonSubstring(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return text;
    }

    // ==================== c. 解析 + 修复 ====================

    private JsonNode parseJsonWithRepair(String json, String original) {
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node != null && node.isObject()) {
                return node;
            }
            throw new LlmException("无法解析 LLM 输出: " + preview(original));
        } catch (JsonProcessingException first) {
            // c-1/c-2：修复单引号与尾随逗号后再试一次
            String repaired = repair(json);
            try {
                JsonNode node = MAPPER.readTree(repaired);
                if (node != null && node.isObject()) {
                    return node;
                }
            } catch (JsonProcessingException ignored) {
                // 落到下面的统一异常
            }
            throw new LlmException("无法解析 LLM 输出: " + preview(original));
        }
    }

    /**
     * 容错修复：把成对出现的单引号替换为双引号，并去掉尾随逗号。
     * 局限性（教学场景可接受）：字符串内部若同时含单引号，可能被误替换；真实生产项目建议直接让模型输出合法 JSON。
     */
    private String repair(String json) {
        String s = json.replaceAll("'([^']*)'", "\"$1\"");
        s = s.replaceAll(",(\\s*})", "$1");
        s = s.replaceAll(",(\\s*])", "$1");
        return s;
    }

    // ==================== 通用小工具 ====================

    private String textOf(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isValueNode()) {
            return node.asText();
        }
        return node.toString();
    }

    private String preview(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > PREVIEW_LEN ? text.substring(0, PREVIEW_LEN) : text;
    }
}