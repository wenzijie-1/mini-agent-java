package com.example.miniagent.runtime;

import com.example.miniagent.domain.ToolCall;
import com.example.miniagent.llm.LlmResponse;

/**
 * 最小路由器：把「直接回复 / 调用工具」的判定逻辑单独抽出，便于单元测试与后续替换更复杂的策略。
 *
 * <p>判定规则（与【约定 C】一致）：
 * <ul>
 *   <li>tool_call 非空且 name 非空 → CALL_TOOL；</li>
 *   <li>tool_call 为空且 final_answer 非空 → DIRECT_REPLY；</li>
 *   <li>其余（两个都空 / name 为空 / resp 为 null）→ INVALID，交由 AgentRuntime 当作「解析失败」处理。</li>
 * </ul>
 */
public final class SimpleRouter {

    /** 路由结论。 */
    public enum Decision {
        /** 直接回复用户。 */
        DIRECT_REPLY,
        /** 调用工具。 */
        CALL_TOOL,
        /** 输出不符合协议。 */
        INVALID
    }

    private SimpleRouter() {
        // 工具类，不实例化
    }

    /**
     * 根据 LLM 输出决定下一步动作。
     *
     * @param resp OutputParser 的解析结果，允许为 null
     * @return 路由结论，永不为 null
     */
    public static Decision decide(LlmResponse resp) {
        if (resp == null) {
            return Decision.INVALID;
        }
        ToolCall call = resp.getToolCall();
        String finalAnswer = resp.getFinalAnswer();

        if (call != null) {
            if (call.getName() == null || call.getName().isBlank()) {
                return Decision.INVALID;    // 有 tool_call 却没名字，视为协议违规
            }
            return Decision.CALL_TOOL;
        }
        if (finalAnswer != null && !finalAnswer.isBlank()) {
            return Decision.DIRECT_REPLY;
        }
        return Decision.INVALID;            // tool_call 与 final_answer 都为空
    }

    /** 用于 trace 落库的字符串形式。 */
    public static String traceValue(Decision decision) {
        switch (decision) {
            case CALL_TOOL:
                return "CALL_TOOL";
            case DIRECT_REPLY:
                return "DIRECT_REPLY";
            default:
                return "INVALID";
        }
    }
}