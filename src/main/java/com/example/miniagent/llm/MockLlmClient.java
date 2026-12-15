package com.example.miniagent.llm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * 测试与离线运行用的 LLM 客户端。
 * 两种模式：
 * 1）预置响应队列：按调用顺序依次返回；用尽后默认重复最后一条，可通过构造器切换为「抛 LlmException」；
 * 2）响应函数：由 Function&lt;List&lt;ChatMessage&gt;, String&gt; 根据消息动态生成返回值。
 * 无论哪种模式，都会记录每次调用收到的消息，供测试断言。
 */
public class MockLlmClient implements LlmClient {

    private final List<String> cannedResponses;
    private final boolean repeatLastWhenExhausted;
    private final Function<List<ChatMessage>, String> responder;

    /** 每次 chat 调用收到的消息快照。 */
    private final List<List<ChatMessage>> receivedCalls = new ArrayList<>();

    /** 预置响应队列模式，用尽后重复最后一条。 */
    public MockLlmClient(List<String> cannedResponses) {
        this(cannedResponses, true, null);
    }

    /** 预置响应队列模式，可指定用尽后是否重复最后一条（false 表示用尽后抛 LlmException）。 */
    public MockLlmClient(List<String> cannedResponses, boolean repeatLastWhenExhausted) {
        this(cannedResponses, repeatLastWhenExhausted, null);
    }

    /** 函数式响应模式。 */
    public MockLlmClient(Function<List<ChatMessage>, String> responder) {
        this(Collections.emptyList(), false, Objects.requireNonNull(responder, "responder 不能为 null"));
    }

    private MockLlmClient(List<String> cannedResponses,
                          boolean repeatLastWhenExhausted,
                          Function<List<ChatMessage>, String> responder) {
        this.cannedResponses = cannedResponses == null ? new ArrayList<>() : new ArrayList<>(cannedResponses);
        this.repeatLastWhenExhausted = repeatLastWhenExhausted;
        this.responder = responder;
    }

    /** 便捷方法：MockLlmClient.scripted(resp1, resp2, ...) */
    public static MockLlmClient scripted(String... responses) {
        Objects.requireNonNull(responses, "responses 不能为 null");
        return new MockLlmClient(Arrays.asList(responses), true);
    }

    /** 便捷方法：严格模式（用尽即抛异常）。 */
    public static MockLlmClient strict(List<String> responses) {
        return new MockLlmClient(responses, false);
    }

    @Override
    public String chat(List<ChatMessage> messages, String toolsSchemaJson) throws LlmException {
        // 1. 记录本次调用收到的消息（做防御性拷贝，避免外部修改影响断言）
        List<ChatMessage> snapshot = new ArrayList<>();
        if (messages != null) {
            for (ChatMessage message : messages) {
                snapshot.add(new ChatMessage(message.getRole(), message.getContent()));
            }
        }
        receivedCalls.add(Collections.unmodifiableList(snapshot));

        int callIndex = receivedCalls.size() - 1;

        // 2. 函数式模式优先
        if (responder != null) {
            String generated = responder.apply(Collections.unmodifiableList(snapshot));
            return generated == null ? "" : generated;
        }

        // 3. 队列模式：按顺序返回
        if (callIndex < cannedResponses.size()) {
            String canned = cannedResponses.get(callIndex);
            return canned == null ? "" : canned;
        }

        // 4. 队列用尽
        if (repeatLastWhenExhausted && !cannedResponses.isEmpty()) {
            return cannedResponses.get(cannedResponses.size() - 1);
        }
        throw new LlmException("MockLlmClient 预置响应已用尽（共 " + cannedResponses.size()
                + " 条，本次是第 " + (callIndex + 1) + " 次调用）");
    }

    // ==================== 测试断言用 ====================

    /** 返回所有历史调用收到的消息（每次调用一个 List，顺序与调用顺序一致）。 */
    public List<List<ChatMessage>> receivedCalls() {
        List<List<ChatMessage>> copy = new ArrayList<>(receivedCalls.size());
        for (List<ChatMessage> call : receivedCalls) {
            copy.add(new ArrayList<>(call));
        }
        return copy;
    }

    /** 第 index 次调用（从 0 开始）收到的消息。 */
    public List<ChatMessage> receivedCall(int index) {
        return new ArrayList<>(receivedCalls.get(index));
    }

    /** 最近一次调用收到的消息。 */
    public List<ChatMessage> lastReceivedCall() {
        return receivedCall(receivedCalls.size() - 1);
    }

    /** chat 被调用的次数。 */
    public int invocationCount() {
        return receivedCalls.size();
    }

    /** 预置响应明细（只读）。 */
    public List<String> cannedResponses() {
        return Collections.unmodifiableList(cannedResponses);
    }
}