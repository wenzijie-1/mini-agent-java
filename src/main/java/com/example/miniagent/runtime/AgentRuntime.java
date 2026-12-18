package com.example.miniagent.runtime;

import com.example.miniagent.context.ContextManager;
import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;
import com.example.miniagent.domain.ToolResult;
import com.example.miniagent.domain.TraceRecord;
import com.example.miniagent.llm.ChatMessage;
import com.example.miniagent.llm.LlmClient;
import com.example.miniagent.llm.LlmException;
import com.example.miniagent.llm.LlmResponse;
import com.example.miniagent.llm.OutputParser;
import com.example.miniagent.session.SessionManager;
import com.example.miniagent.tool.Tool;
import com.example.miniagent.tool.ToolException;
import com.example.miniagent.tool.ToolRegistry;
import com.example.miniagent.trace.TraceLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 运行时主循环（Step 5）。
 *
 * <p>循环四步：
 * <ol>
 *   <li>第 1 步 接收输入：getOrCreate 会话 → 写入 USER_INPUT → 组装 system prompt（工具清单 + 输出协议）；</li>
 *   <li>第 2 步 决策：context.build 组装上下文 → llm.chat → parser.parse → 分流「直接回复 / 调用工具」；</li>
 *   <li>第 3 步 调用工具：未知工具、参数校验失败、工具抛异常，全部转成 ToolResult.fail 回灌，不向外抛；</li>
 *   <li>第 4 步 结果判断：终止条件判断 or 继续下一轮。</li>
 * </ol>
 *
 * <p>五条终止条件：
 * <ul>
 *   <li>a. 得到 final_answer；</li>
 *   <li>b. turn >= config.maxLoopTurns；</li>
 *   <li>c. LLM 输出连续 2 次解析失败；</li>
 *   <li>d. 工具连续 2 次失败（success=false）；</li>
 *   <li>e. LlmException（内部重试已耗尽）→ 返回友好文本。</li>
 * </ul>
 *
 * <p>{@link #run(String, String)} 保证不向外抛任何异常：最外层 catch(Throwable) 兜底返回错误文本。
 *
 * <p>注意：本项目 domain / llm 是 private 字段 + getter/setter 风格，本类全部走 getter/setter。
 */
public class AgentRuntime {

    // ==================== 常量 ====================



    // ==================== 依赖 ====================

    private static final Logger log = LoggerFactory.getLogger(AgentRuntime.class);

    private final LlmClient llm;
    private final ToolRegistry registry;
    private final SessionManager sessions;
    private final ContextManager context;
    private final TraceLogger trace;
    private final AgentConfig config;
    private final OutputParser parser;

    /**
     * 主构造器：签名与【约定 B】完全一致，不得修改。
     * OutputParser 在构造器内创建。
     */
    public AgentRuntime(LlmClient llm, ToolRegistry registry, SessionManager sessions,
                        ContextManager context, TraceLogger trace, AgentConfig config) {
        this(llm, registry, sessions, context, trace, config, new OutputParser());
    }

    /**
     * 便于测试的重载构造器：允许注入 OutputParser。
     * 不删除、不修改上面的主构造器。
     */
    public AgentRuntime(LlmClient llm, ToolRegistry registry, SessionManager sessions,
                        ContextManager context, TraceLogger trace, AgentConfig config,
                        OutputParser parser) {
        this.llm = llm;
        this.registry = registry;
        this.sessions = sessions;
        this.context = context;
        this.trace = trace;
        this.config = config;
        this.parser = (parser == null) ? new OutputParser() : parser;
    }

    // ==================== 对外入口 ====================

    /**
     * 执行一次用户请求，返回给用户的文本。
     * 任何异常路径都返回文本，绝不向调用方抛出运行时异常。
     */
    public String run(String sessionId, String userInput) {
        try {
            return doRun(sessionId, userInput == null ? "" : userInput);
        } catch (Throwable t) {
            // 最外层兜底：包括 Error 在内，一律转成错误说明文本
            safeLogTurn(sessionId, 0, "STOP", "未捕获异常：" + safeMessage(t));
            log.error("AgentRuntime.run 兜底捕获异常, sessionId={}", sessionId, t);
            return "运行时发生内部错误，本次执行已中断：" + safeMessage(t);
        }
    }

    /**
     * 一次完整的 Agent 执行：
     * 接收输入 → 问模型（直接回复 or 调工具）→ 调用工具 → 根据结果判断继续还是返回。
     */
    private String doRun(String sessionId, String userInput) {
        final String userId = "user-default";
        final int maxTurns = config.getMaxLoopTurns() <= 0 ? 1 : config.getMaxLoopTurns();
        final int maxParseFailures = 2;   // 连续解析失败上限
        final int maxToolFailures = 2;    // 连续工具失败上限

        // ==================== 第 1 步：接收用户输入 ====================
        sessions.getOrCreate(sessionId, userId);
        sessions.appendMessage(sessionId, Message.userInput(userInput));

        // 固定指令：工具清单 + 输出协议，一起放进 system prompt
        final String toolsSchemaJson = registry.toLlmSchemaJson();
        final String systemPrompt =
                "你是一个最小可用 Agent。可用工具如下（JSON Schema）：\n" + toolsSchemaJson + "\n"
                        + "你每次只能输出一行 JSON，不要输出任何其他文字，格式固定为：\n"
                        + "{\"thought\":\"思考过程\",\"tool_call\":{\"name\":\"工具名\",\"arguments\":{...}},\"final_answer\":null}\n"
                        + "不需要调用工具时，tool_call 写 null，final_answer 写最终回答。\n"
                        + "需要调用工具时，final_answer 写 null；一次只能调用一个工具，参数必须符合上面的 Schema。";

        final OutputParser outputParser = new OutputParser();

        int turn = 0;                  // 本次请求内的循环轮次
        int parseFailures = 0;         // 连续解析失败次数
        int toolFailures = 0;          // 连续工具失败次数
        String lastObservation = "（暂无工具结果）";

        while (turn < maxTurns) {
            turn++;
            Session session = sessions.get(sessionId);
            session.setTurnCount(session.getTurnCount() + 1);

            // ==================== 第 2 步：决策 ====================
            String raw;
            try {
                List<ChatMessage> ctx = context.build(session, systemPrompt);
                raw = llm.chat(ctx, toolsSchemaJson);
            } catch (RuntimeException e) {
                trace.logTurn(sessionId, turn, "STOP", "LLM 调用失败：" + e.getMessage());
                sessions.save(session);
                return "LLM 调用失败，请稍后重试。原因：" + e.getMessage();
            }

            // 解析模型输出：失败时为 null
            LlmResponse resp;
            try {
                resp = outputParser.parse(raw);
            } catch (LlmException e) {
                resp = null;
            }

            boolean hasCall = resp != null && resp.getToolCall() != null
                    && resp.getToolCall().getName() != null
                    && !resp.getToolCall().getName().isBlank();
            boolean hasAnswer = resp != null && resp.getFinalAnswer() != null
                    && !resp.getFinalAnswer().isBlank();

            // ---------- 分支 0：解析失败，或既没有工具调用也没有最终答案 ----------
            if (!hasCall && !hasAnswer) {
                parseFailures++;
                trace.logTurn(sessionId, turn, "CONTINUE", "LLM 输出不可解析，第 " + parseFailures + " 次");
                if (parseFailures >= maxParseFailures) {
                    trace.logTurn(sessionId, turn, "STOP", "连续 " + maxParseFailures + " 次解析失败");
                    sessions.save(session);
                    return "LLM 输出格式异常，请重试";
                }
                // 把格式要求当作用户消息回灌，给模型一次改正机会
                sessions.appendMessage(sessionId, Message.userInput(
                        "你上一次的输出不符合约定，请只输出一行合法 JSON："
                                + "{\"thought\":\"...\",\"tool_call\":null,\"final_answer\":\"回答\"} 或 "
                                + "{\"thought\":\"...\",\"tool_call\":{\"name\":\"工具名\",\"arguments\":{...}},\"final_answer\":null}"));
                continue;
            }
            parseFailures = 0;

            // 思考过程写入会话（空内容不写）
            if (resp.getThought() != null && !resp.getThought().isBlank()) {
                sessions.appendMessage(sessionId, Message.thought(resp.getThought()));
            }

            // ---------- 分支 A：直接回复，循环结束 ----------
            if (!hasCall) {
                trace.logTurn(sessionId, turn, "DIRECT_REPLY", "模型未请求工具，直接给出回答");
                sessions.appendMessage(sessionId, Message.finalAnswer(resp.getFinalAnswer()));
                sessions.save(session);
                return resp.getFinalAnswer();
            }

            // ==================== 第 3 步：调用工具 ====================
            ToolCall call = resp.getToolCall();
            String toolName = call.getName().trim();
            Map<String, Object> arguments = call.getArguments() == null
                    ? new LinkedHashMap<>() : call.getArguments();
            String traceId = UUID.randomUUID().toString().substring(0, 8);
            long startedAt = System.currentTimeMillis();

            ToolResult result;
            Optional<Tool> found = registry.find(toolName);

            if (found.isEmpty()) {
                // 异常①：工具不存在 → 不抛异常，返回可用工具清单让模型改道
                trace.logTurn(sessionId, turn, "CALL_TOOL", "模型请求了不存在的工具：" + toolName);
                result = ToolResult.fail(
                        "未知工具 " + toolName + "，可用工具：" + String.join(",", registry.toolNames()),
                        System.currentTimeMillis() - startedAt);
            } else {
                Tool tool = found.get();
                trace.logTurn(sessionId, turn, "CALL_TOOL", "调用工具 " + toolName + "，参数 " + arguments);

                // 异常②：必填参数缺失 → 不执行工具，返回明确的校验说明
                String missing = null;
                Object required = tool.parametersSchema() == null
                        ? null : tool.parametersSchema().get("required");
                if (required instanceof List<?> requiredList) {
                    for (Object key : requiredList) {
                        Object value = arguments.get(String.valueOf(key));
                        if (value == null || String.valueOf(value).isBlank()) {
                            missing = String.valueOf(key);
                            break;
                        }
                    }
                }

                if (missing != null) {
                    result = ToolResult.fail("参数校验失败：缺少必填参数 " + missing,
                            System.currentTimeMillis() - startedAt);
                } else {
                    // 异常③：工具内部异常 → 转成失败结果回灌，程序不崩
                    ToolResult executed = null;
                    String errorText = null;
                    try {
                        executed = tool.execute(arguments);
                        if (executed == null) {
                            errorText = "工具 " + toolName + " 返回了 null";
                        }
                    } catch (ToolException e) {
                        errorText = "工具 " + toolName + " 执行失败：" + e.getMessage();
                    } catch (RuntimeException e) {
                        errorText = "工具 " + toolName + " 抛出运行时异常：" + e.getMessage();
                    }
                    result = (executed != null)
                            ? executed
                            : ToolResult.fail(errorText, System.currentTimeMillis() - startedAt);
                }
            }

            long latencyMs = System.currentTimeMillis() - startedAt;
            boolean success = result.isSuccess();
            String observation = success
                    ? (result.getOutput() == null ? "" : result.getOutput())
                    : (result.getError() == null ? "工具执行失败" : result.getError());

            // 工具的「调用」与「结果」成对写入会话，成功失败都写
            sessions.appendMessage(sessionId, Message.toolCall(call, traceId));
            sessions.appendMessage(sessionId, Message.toolResult(observation, traceId));

            // 每次工具调用都留一条 trace
            TraceRecord record = new TraceRecord();
            record.setTraceId(traceId);
            record.setSessionId(sessionId);
            record.setTurn(turn);
            record.setToolName(toolName);
            record.setArgs(arguments);
            record.setResult(observation);
            record.setStatus(success ? "success" : "error");
            record.setLatencyMs(latencyMs);
            record.setError(success ? null : result.getError());
            record.setTimestamp(System.currentTimeMillis());
            trace.logTrace(record);

            lastObservation = observation;
            toolFailures = success ? 0 : toolFailures + 1;

            // ==================== 第 4 步：结果判断 ====================
            if (toolFailures >= maxToolFailures) {
                trace.logTurn(sessionId, turn, "STOP", "工具连续 " + toolFailures + " 次失败");
                sessions.save(session);
                return "工具反复执行失败：" + lastObservation;
            }
            trace.logTurn(sessionId, turn, "CONTINUE", "工具结果已写入会话，继续下一轮决策");
        }

        // 循环正常结束 = 达到最大轮次
        trace.logTurn(sessionId, turn, "STOP", "达到最大轮次限制 " + maxTurns);
        Session session = sessions.get(sessionId);
        sessions.save(session);
        return "已达到最大轮次限制（" + maxTurns + "），目前掌握的信息：" + lastObservation + "。";
    }
    // ==================== 私有辅助方法 ====================

    private String safeMessage(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String m = t.getMessage();
        return (m == null || m.isBlank()) ? t.getClass().getSimpleName() : m;
    }

    /** 记录每轮决策：decision ∈ DIRECT_REPLY / CALL_TOOL / CONTINUE / STOP。 */
    private void safeLogTurn(String sessionId, int turn, String decision, String reason) {
        log.info("决策记录 sessionId={}, turn={}, decision={}, reason={}", sessionId, turn, decision, reason);
        try {
            trace.logTurn(sessionId, turn, decision, reason);
        } catch (RuntimeException e) {
            log.warn("TraceLogger.logTurn 失败（已忽略）：{}", safeMessage(e));
        }
    }

    // -------------------- 参数 Schema 校验 --------------------

}