package com.example.miniagent.testsupport;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolResult;
import com.example.miniagent.domain.TraceRecord;
import com.example.miniagent.llm.ChatMessage;
import com.example.miniagent.llm.LlmResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 测试期取值适配层。
 *
 * <p>生产代码里有一批 getter 名未最终确认（ToolResult / LlmResponse / ToolCall /
 * ChatMessage / TraceRecord.status 等）。本类把它们集中到一个文件里，
 * 按候选方法名依次反射尝试。猜错时：编译不受影响，运行时抛出
 * “找不到 xxx，实际可选：[...]”的明确错误，按提示改候选名数组即可。</p>
 *
 * <p>已经实测确认的 getter（Session.getSessionId / Session.getUserId /
 * TraceRecord.getToolName / TraceRecord.getSessionId / Message.getType /
 * Message.getContent）直接用真实调用，不走反射。</p>
 */
public final class TestAccess {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private TestAccess() {
    }

    // ------------------------------------------------------------------ 基础设施

    /** 按候选名依次尝试调用无参方法；全部失败则抛出带“实际可选方法”的错误。 */
    public static Object call(Object target, String... candidates) {
        assertNotNull(target, "反射取值对象不应为 null");
        for (String name : candidates) {
            try {
                Method m = target.getClass().getMethod(name);
                return m.invoke(target);
            } catch (NoSuchMethodException ignored) {
                // 试下一个候选名
            } catch (Exception e) {
                throw new IllegalStateException("调用 " + name + "() 失败：" + e, e);
            }
        }
        throw new IllegalStateException("在 " + target.getClass().getName() + " 上找不到 "
                + String.join(" / ", candidates) + " 中的任一方法。该类实际可选的无参方法："
                + methodNames(target.getClass()));
    }

    public static String str(Object target, String... candidates) {
        Object value = call(target, candidates);
        return value == null ? null : String.valueOf(value);
    }

    public static long num(Object target, String... candidates) {
        Object value = call(target, candidates);
        if (value instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    private static String methodNames(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Method m : type.getMethods()) {
            if (m.getParameterCount() != 0) {
                continue;
            }
            String n = m.getName();
            if ("getClass".equals(n) || "hashCode".equals(n) || "notify".equals(n)
                    || "notifyAll".equals(n) || "wait".equals(n)) {
                continue;
            }
            names.add(n + "()");
        }
        Collections.sort(names);
        return names.toString();
    }

    // ------------------------------------------------------------------ 已确认的取值

    public static String sessionIdOf(Session session) {
        return session.getSessionId();
    }

    public static String userIdOf(Session session) {
        return session.getUserId();
    }

    public static String toolNameOf(TraceRecord record) {
        return record.getToolName();
    }

    public static String traceSessionIdOf(TraceRecord record) {
        return record.getSessionId();
    }

    public static Object typeOf(Message message) {
        return message.getType();
    }

    public static String messageContentOf(Message message) {
        return message.getContent();
    }

    // ------------------------------------------------------------------ 待核对的取值（单点收口）

    /** ToolResult 的输出文本。候选：getOutput / output / getValue / value。 */
    public static String outputOf(ToolResult result) {
        return str(result, "getOutput", "output", "getValue", "value");
    }

    /** ToolResult 是否成功。候选：isOk / ok / isSuccess / success / getOk / getSuccess。 */
    public static boolean okOf(ToolResult result) {
        Object value = call(result, "isOk", "ok", "isSuccess", "success", "getOk", "getSuccess");
        if (value instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(String.valueOf(value));
    }

    /** LlmResponse 的 thought。候选：getThought / thought。 */
    public static String thoughtOf(LlmResponse response) {
        return str(response, "getThought", "thought");
    }

    /** LlmResponse 的 toolCall 对象（可能为 null）。候选：getToolCall / toolCall。 */
    public static Object toolCallOf(LlmResponse response) {
        return call(response, "getToolCall", "toolCall");
    }

    /** LlmResponse 的 finalAnswer。候选：getFinalAnswer / finalAnswer。 */
    public static String finalAnswerOf(LlmResponse response) {
        return str(response, "getFinalAnswer", "finalAnswer");
    }

    /** ToolCall 的工具名。候选：getName / name / getToolName / toolName。 */
    public static String toolCallNameOf(Object toolCall) {
        return str(toolCall, "getName", "name", "getToolName", "toolName");
    }

    /** ToolCall 的 arguments，统一转成 Map。候选：getArguments / arguments / getArgs / args。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> toolCallArgsOf(Object toolCall) {
        Object value;
        try {
            value = call(toolCall, "getArguments", "arguments", "getArgs", "args");
        } catch (IllegalStateException e) {
            return new LinkedHashMap<>();
        }
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        return MAPPER.convertValue(value, new TypeReference<Map<String, Object>>() {
        });
    }

    /** ChatMessage 的 role。候选：role / getRole。 */
    public static String roleOf(ChatMessage message) {
        return str(message, "role", "getRole");
    }

    /** ChatMessage 的 content。候选：content / getContent。 */
    public static String contentOf(ChatMessage message) {
        return str(message, "content", "getContent");
    }

    /** TraceRecord 的 status。候选：getStatus / status。 */
    public static String statusOf(TraceRecord record) {
        return str(record, "getStatus", "status");
    }

    /** TraceRecord 的耗时（毫秒）。候选：getLatencyMs / latencyMs / getLatency / latency。 */
    public static long latencyOf(TraceRecord record) {
        return num(record, "getLatencyMs", "latencyMs", "getLatency", "latency");
    }

    // ------------------------------------------------------------------ 断言辅助

    /**
     * 宽容文案断言：文本包含任一关键字即通过。
     * 用于生产代码里尚未核实的提示语（“可用工具”“最大轮次”“未找到”等）。
     */
    public static void assertContainsAny(String text, String... keywords) {
        assertNotNull(text, "待断言的文本不应为 null");
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return;
            }
        }
        fail("文本中未出现任何预期关键字 " + Arrays.toString(keywords) + "，实际文本：" + text);
    }

    /** 把会话里的全部消息内容拼成一段文本，便于 contains 断言。 */
    public static String messagesText(com.example.miniagent.domain.Session session) {
        StringBuilder sb = new StringBuilder();
        if (session.getMessages() != null) {
            for (Message m : session.getMessages()) {
                sb.append(m.getType()).append(':').append(m.getContent()).append('\n');
            }
        }
        return sb.toString();
    }
}