package com.example.miniagent.llm;

import com.example.miniagent.domain.ToolCall;

/**
 * LLM 输出协议的解析结果。
 * 三者关系：有 toolCall 时 finalAnswer 必为 null；无 toolCall 时 finalAnswer 应有值。
 */
public class LlmResponse {

    private String thought;
    private ToolCall toolCall;
    private String finalAnswer;

    public LlmResponse() {
    }

    public LlmResponse(String thought, ToolCall toolCall, String finalAnswer) {
        this.thought = thought;
        this.toolCall = toolCall;
        this.finalAnswer = finalAnswer;
    }

    public String getThought() {
        return thought;
    }

    public void setThought(String thought) {
        this.thought = thought;
    }

    public ToolCall getToolCall() {
        return toolCall;
    }

    public void setToolCall(ToolCall toolCall) {
        this.toolCall = toolCall;
    }

    public String getFinalAnswer() {
        return finalAnswer;
    }

    public void setFinalAnswer(String finalAnswer) {
        this.finalAnswer = finalAnswer;
    }

    /** 是否要求调用工具。 */
    public boolean hasToolCall() {
        return toolCall != null;
    }

    /** 是否有可用最终答案。 */
    public boolean hasFinalAnswer() {
        return finalAnswer != null && !finalAnswer.isBlank();
    }

    @Override
    public String toString() {
        return "LlmResponse{thought='" + thought + "', toolCall=" + toolCall
                + ", finalAnswer='" + finalAnswer + "'}";
    }
}