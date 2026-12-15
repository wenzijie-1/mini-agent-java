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

import java.util.ArrayList;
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

    /** 未显式指定用户时使用的默认 userId（run 只有 sessionId 参数）。 */
    public static final String DEFAULT_USER_ID = "user-default";

    /** LLM 输出连续解析失败多少次后放弃（终止条件 c）。 */
    private static final int MAX_PARSE_FAILURES = 2;

    /** 工具连续失败多少次后放弃（终止条件 d）。 */
    private static final int MAX_TOOL_FAILURES = 2;

    /** traceId 取 UUID 前 8 位。 */
    private static final int TRACE_ID_LENGTH = 8;

    /**
     * system prompt 模板：%s 处填工具清单 JSON。
     * 用常量字符串 + 占位符，以后改协议只改这一处。
     */
    public static final String SYSTEM_PROMPT_TEMPLATE =
            "你是一个最小可用的智能体（Agent）。工作方式：先判断能否直接回答，需要外部能力时调用工具，"
                    + "看到工具结果后再继续判断，直到给出最终回答。\n"
                    + "\n"
                    + "【可用工具清单（JSON Schema）】\n"
                    + "%s\n"
                    + "\n"
                    + "【输出协议（必须严格遵守）】\n"
                    + "1. 每次只输出一个 JSON 对象，不要输出任何额外文字，不要使用 Markdown 代码块。\n"
                    + "2. 需要调用工具时，输出：\n"
                    + "{\"thought\":\"你的思考\",\"tool_call\":{\"name\":\"工具名\",\"arguments\":{\"参数名\":\"参数值\"}},\"final_answer\":null}\n"
                    + "3. 不需要工具、可以直接回答时，输出：\n"
                    + "{\"thought\":\"你的思考\",\"tool_call\":null,\"final_answer\":\"给用户的回答\"}\n"
                    + "4. 一次只允许一个 tool_call；tool_call 与 final_answer 二选一。\n"
                    + "5. arguments 的键必须与工具 parametersSchema 中的定义一致，必填项不能缺失。\n"
                    + "6. 不要自己编造工具结果；工具结果会由系统在下一轮以工具结果消息的形式提供给你。";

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

    private String doRun(String sessionId, String userInput) {
        // ==================== 第 1 步：接收用户输入 ====================
        Session session = sessions.getOrCreate(sessionId, DEFAULT_USER_ID);
        sessions.appendMessage(sessionId, Message.userInput(userInput));
        session = refresh(sessionId, session);

        final String systemPrompt = buildSystemPrompt();
        final String toolsSchemaJson = registry.toLlmSchemaJson();
        final int maxTurns = config.getMaxLoopTurns() <= 0 ? 1 : config.getMaxLoopTurns();

        int turn = 0;                       // 已进行的循环轮次
        int parseFailures = 0;              // 连续解析失败次数
        int consecutiveToolFailures = 0;    // 连续工具失败次数
        String lastObservation = "（还没有任何工具结果）";

        while (turn < maxTurns) {
            turn++;
            session = refresh(sessionId, session);

            // ==================== 第 2 步：决策 ====================
            String raw;
            try {
                List<ChatMessage> ctx = context.build(session, systemPrompt);
                raw = llm.chat(ctx, toolsSchemaJson);
            } catch (LlmException e) {
                // 终止条件 e：LlmClient 内部重试已耗尽
                safeLogTurn(sessionId, turn, "STOP", "LLM 调用失败（重试已耗尽）：" + safeMessage(e));
                log.warn("LLM 调用失败, sessionId={}, turn={}", sessionId, turn, e);
                return finish(sessionId, session, "LLM 调用失败，请稍后重试。原因：" + safeMessage(e));
            } catch (RuntimeException e) {
                // LLM 实现抛了非 LlmException 的运行时异常，同样不许漏出去
                safeLogTurn(sessionId, turn, "STOP", "LLM 调用抛出非预期异常：" + safeMessage(e));
                log.warn("LLM 调用抛出非预期异常, sessionId={}, turn={}", sessionId, turn, e);
                return finish(sessionId, session, "LLM 调用异常，请稍后重试。原因：" + safeMessage(e));
            }

            LlmResponse resp = parseOrNull(raw);
            SimpleRouter.Decision decision = (resp == null)
                    ? SimpleRouter.Decision.INVALID
                    : SimpleRouter.decide(resp);

            // ---------- 分支 0：输出不可解析 / 协议不完整 ----------
            if (decision == SimpleRouter.Decision.INVALID) {
                parseFailures++;
                safeLogTurn(sessionId, turn, "CONTINUE", "LLM 输出不可解析，第 " + parseFailures + " 次");
                log.warn("LLM 输出不可解析, sessionId={}, turn={}, raw={}", sessionId, turn, raw);

                if (parseFailures >= MAX_PARSE_FAILURES) {
                    // 终止条件 c
                    safeLogTurn(sessionId, turn, "STOP", "连续 " + MAX_PARSE_FAILURES + " 次解析失败，放弃本次执行");
                    return finish(sessionId, session, "LLM 输出格式异常，请重试");
                }

                // 把错误以 USER 消息回灌，给模型一次改正的机会
                sessions.appendMessage(sessionId, Message.userInput(
                        "你上一次的输出无法按约定解析。请只输出一个合法 JSON 对象，严格遵守："
                                + "{\"thought\":\"...\",\"tool_call\":null 或 {\"name\":\"工具名\",\"arguments\":{...}},\"final_answer\":\"...\"}"));
                session = refresh(sessionId, session);
                countTurnAndSave(sessionId, session);
                continue;
            }

            // 解析成功：连续失败计数清零
            parseFailures = 0;

            // 思考过程写入 session（空内容不写）
            String thought = resp.getThought();
            if (thought != null && !thought.isBlank()) {
                sessions.appendMessage(sessionId, Message.thought(thought));
                session = refresh(sessionId, session);
            }

            // ---------- 分支 A：直接回复 ----------
            if (decision == SimpleRouter.Decision.DIRECT_REPLY) {
                safeLogTurn(sessionId, turn, "DIRECT_REPLY", "模型未请求工具，直接给出最终回答");
                log.info("决策=DIRECT_REPLY, sessionId={}, turn={}", sessionId, turn);
                return finish(sessionId, session, resp.getFinalAnswer());
            }

            // ---------- 分支 B：调用工具（第 3 步） ----------
            ToolCall call = resp.getToolCall();
            String toolName = (call.getName() == null) ? "" : call.getName().trim();
            Map<String, Object> arguments = (call.getArguments() == null)
                    ? new LinkedHashMap<>() : call.getArguments();
            String traceId = newTraceId();
            long started = System.currentTimeMillis();

            Optional<Tool> found = registry.find(toolName);
            ToolResult result;

            if (found.isEmpty()) {
                // 异常处理①：未知工具——不抛异常，返回可用工具清单让模型自己改道
                long latencyMs = System.currentTimeMillis() - started;
                result = ToolResult.fail(
                        "未知工具 " + toolName + "，可用工具：" + String.join(",", registry.toolNames()), latencyMs);
                safeLogTurn(sessionId, turn, "CALL_TOOL", "模型请求了不存在的工具：" + toolName);
                log.warn("未知工具, sessionId={}, turn={}, name={}", sessionId, turn, toolName);
            } else {
                Tool tool = found.get();
                safeLogTurn(sessionId, turn, "CALL_TOOL", "调用工具 " + toolName + "，参数 " + arguments);
                log.info("决策=CALL_TOOL, sessionId={}, turn={}, tool={}, args={}", sessionId, turn, toolName, arguments);

                String validationError = validateArguments(tool, arguments);
                if (validationError != null) {
                    // 异常处理②：参数 Schema 不符——返回明确的校验失败说明
                    long latencyMs = System.currentTimeMillis() - started;
                    result = ToolResult.fail(validationError, latencyMs);
                    log.warn("参数校验失败, sessionId={}, turn={}, tool={}, reason={}",
                            sessionId, turn, toolName, validationError);
                } else {
                    ToolResult executed = null;
                    String errorText = null;
                    try {
                        executed = tool.execute(arguments);
                        if (executed == null) {
                            errorText = "工具 " + toolName + " 返回了 null 结果";
                        }
                    } catch (ToolException e) {
                        // 异常处理③：工具自己声明的业务异常
                        errorText = "工具 " + toolName + " 执行失败：" + safeMessage(e);
                    } catch (RuntimeException e) {
                        // 异常处理③：工具实现里的任何运行时异常
                        errorText = "工具 " + toolName + " 抛出运行时异常：" + safeMessage(e);
                    }
                    if (executed != null) {
                        result = executed;      // 保留工具自己填的 output / latencyMs
                    } else {
                        long latencyMs = System.currentTimeMillis() - started;
                        result = ToolResult.fail(errorText, latencyMs);
                    }
                }
            }

            long latencyMs = System.currentTimeMillis() - started;
            boolean success = result.isSuccess();
            String observation = success
                    ? (result.getOutput() == null ? "" : result.getOutput())
                    : (result.getError() == null ? "工具执行失败（无错误信息）" : result.getError());

            // 工具调用与结果成对写入 session（成功与否都写）
            sessions.appendMessage(sessionId, Message.toolCall(call, traceId));
            sessions.appendMessage(sessionId, Message.toolResult(observation, traceId));
            session = refresh(sessionId, session);

            // 每个工具调用都产生一条 TraceRecord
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
            safeLogTrace(record);

            lastObservation = observation;
            consecutiveToolFailures = success ? 0 : consecutiveToolFailures + 1;
            countTurnAndSave(sessionId, session);

            // ==================== 第 4 步：结果判断 ====================
            // 4.1 工具执行成功，且这一轮 LLM 顺带给了最终答案 → 直接返回
            String sameTurnAnswer = resp.getFinalAnswer();
            if (success && sameTurnAnswer != null && !sameTurnAnswer.isBlank()) {
                safeLogTurn(sessionId, turn, "DIRECT_REPLY", "工具执行成功后同一轮给出了最终回答");
                return finish(sessionId, session, sameTurnAnswer);
            }

            // 4.2 终止条件 d：工具连续失败
            if (consecutiveToolFailures >= MAX_TOOL_FAILURES) {
                safeLogTurn(sessionId, turn, "STOP",
                        "工具连续 " + consecutiveToolFailures + " 次失败（success=false），放弃本次执行");
                return finish(sessionId, session, "工具反复执行失败：" + lastObservation);
            }

            // 4.3 继续循环：工具结果已进会话，回到第 2 步
            safeLogTurn(sessionId, turn, "CONTINUE", "工具结果已写入会话，继续下一轮决策");
        }

        // ==================== 终止条件 b：达到最大轮次 ====================
        safeLogTurn(sessionId, turn, "STOP", "达到最大轮次限制 " + maxTurns);
        return finish(sessionId, session, "已达到最大轮次限制（" + maxTurns + "），这是目前掌握的信息："
                + lastObservation + "。你可以补充更明确的信息后让我继续。");
    }

    // ==================== 私有辅助方法 ====================

    /** 解析 LLM 原始输出；解析异常只算「这次失败」，不向外抛。 */
    private LlmResponse parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return parser.parse(raw);
        } catch (RuntimeException e) {
            log.warn("OutputParser 解析失败: {}", safeMessage(e));
            return null;
        }
    }

    /** 组装 system prompt：%s 填工具清单；工具描述里若有 % 先转义，避免 String.format 抛异常。 */
    private String buildSystemPrompt() {
        String toolsJson = registry.toLlmSchemaJson();
        if (toolsJson == null) {
            toolsJson = "[]";
        }
        return String.format(SYSTEM_PROMPT_TEMPLATE, toolsJson.replace("%", "%%"));
    }

    /** 返回最终答案：写 FINAL_ANSWER 消息 → 累加 turnCount → 落盘。 */
    private String finish(String sessionId, Session session, String answer) {
        String text = (answer == null || answer.isBlank()) ? "（模型没有给出内容）" : answer;
        sessions.appendMessage(sessionId, Message.finalAnswer(text));
        countTurnAndSave(sessionId, session);
        return text;
    }

    /** turnCount 在 Session 上累加并保存（Session.addMessage 不会自增轮次，轮次由 runtime 维护）。 */
    private void countTurnAndSave(String sessionId, Session session) {
        Session current = refresh(sessionId, session);
        current.setTurnCount(current.getTurnCount() + 1);
        sessions.save(current);
    }

    /** 重新取一次会话，保证拿到 append 之后的最新状态。 */
    private Session refresh(String sessionId, Session fallback) {
        Session latest = sessions.get(sessionId);
        return (latest == null) ? fallback : latest;
    }

    private String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, TRACE_ID_LENGTH);
    }

    private String safeMessage(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String m = t.getMessage();
        return (m == null || m.isBlank()) ? t.getClass().getSimpleName() : m;
    }

    /** trace 写失败不能影响主流程。 */
    private void safeLogTrace(TraceRecord record) {
        try {
            trace.logTrace(record);
        } catch (RuntimeException e) {
            log.warn("TraceLogger.logTrace 失败（已忽略）：{}", safeMessage(e));
        }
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

    /**
     * 按工具自己声明的 parametersSchema 做最小校验：
     * 必填项缺失 / 类型不符 都返回可读的中文说明；通过则返回 null。
     */
    private String validateArguments(Tool tool, Map<String, Object> arguments) {
        Map<String, Object> schema;
        try {
            schema = tool.parametersSchema();
        } catch (RuntimeException e) {
            return "无法读取工具 " + tool.name() + " 的参数 Schema：" + safeMessage(e);
        }
        if (schema == null || schema.isEmpty()) {
            return null;    // 没声明 Schema 就跳过校验
        }

        Object requiredObj = schema.get("required");
        if (requiredObj instanceof List<?>) {
            List<String> missing = new ArrayList<>();
            for (Object item : (List<?>) requiredObj) {
                String key = String.valueOf(item);
                if (!arguments.containsKey(key) || arguments.get(key) == null) {
                    missing.add(key);
                }
            }
            if (!missing.isEmpty()) {
                return "参数校验失败：缺少必填字段 " + String.join("、", missing)
                        + "；该工具的必填字段是 " + requiredObj + "，请补齐后重试";
            }
        }

        Object propsObj = schema.get("properties");
        if (propsObj instanceof Map<?, ?>) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) propsObj).entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (!arguments.containsKey(key)) {
                    continue;   // 非必填且未提供 → 跳过
                }
                Object value = arguments.get(key);
                if (value == null) {
                    continue;
                }
                Object expectedType = null;
                if (entry.getValue() instanceof Map<?, ?>) {
                    expectedType = ((Map<?, ?>) entry.getValue()).get("type");
                }
                if (expectedType == null) {
                    continue;
                }
                if (!typeMatches(String.valueOf(expectedType), value)) {
                    return "参数校验失败：字段 " + key + " 期望类型 " + expectedType
                            + "，实际是 " + value.getClass().getSimpleName() + "（值：" + value + "）";
                }
            }
        }
        return null;
    }

    /** JSON Schema 的 type 与实际 Java 类型的粗略映射。 */
    private boolean typeMatches(String expected, Object actual) {
        switch (expected) {
            case "string":
                return actual instanceof String;
            case "integer":
                return actual instanceof Integer || actual instanceof Long
                        || actual instanceof Short || actual instanceof Byte;
            case "number":
                return actual instanceof Number;
            case "boolean":
                return actual instanceof Boolean;
            case "array":
                return actual instanceof List<?>;
            case "object":
                return actual instanceof Map<?, ?>;
            default:
                return true;    // 未识别的类型不拦
        }
    }
}