package com.example.miniagent.llm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MockLlmClientTest {

    private static final String RESP_ANSWER =
            "{\"thought\":\"直接回答\",\"tool_call\":null,\"final_answer\":\"你好\"}";
    private static final String RESP_TOOL =
            "{\"thought\":\"要调工具\",\"tool_call\":{\"name\":\"get_weather\",\"arguments\":{\"city\":\"上海\"}},\"final_answer\":null}";

    @Test
    @DisplayName("按调用顺序依次返回预置响应")
    void returnsCannedResponsesInOrder() {
        MockLlmClient mock = MockLlmClient.scripted(RESP_ANSWER, RESP_TOOL);

        String first = mock.chat(List.of(ChatMessage.user("你好")), "[]");
        String second = mock.chat(List.of(ChatMessage.user("上海天气")), "[]");

        assertEquals(RESP_ANSWER, first);
        assertEquals(RESP_TOOL, second);
        assertEquals(2, mock.invocationCount());
    }

    @Test
    @DisplayName("用尽后默认重复最后一条")
    void repeatsLastWhenExhausted() {
        MockLlmClient mock = MockLlmClient.scripted(RESP_ANSWER);

        assertEquals(RESP_ANSWER, mock.chat(List.of(ChatMessage.user("1")), "[]"));
        assertEquals(RESP_ANSWER, mock.chat(List.of(ChatMessage.user("2")), "[]"));
        assertEquals(RESP_ANSWER, mock.chat(List.of(ChatMessage.user("3")), "[]"));
    }

    @Test
    @DisplayName("严格模式：用尽后抛 LlmException")
    void throwsWhenExhaustedInStrictMode() {
        MockLlmClient mock = MockLlmClient.strict(List.of(RESP_ANSWER));

        assertEquals(RESP_ANSWER, mock.chat(List.of(ChatMessage.user("1")), "[]"));
        assertThrows(LlmException.class, () -> mock.chat(List.of(ChatMessage.user("2")), "[]"));
    }

    @Test
    @DisplayName("记录每次调用收到的 messages")
    void recordsReceivedMessages() {
        MockLlmClient mock = MockLlmClient.scripted(RESP_ANSWER);

        mock.chat(List.of(ChatMessage.system("你是 Agent"), ChatMessage.user("你好")), "[]");

        List<List<ChatMessage>> calls = mock.receivedCalls();
        assertEquals(1, calls.size());
        assertEquals(2, calls.get(0).size());
        assertEquals("system", calls.get(0).get(0).getRole());
        assertEquals("你是 Agent", calls.get(0).get(0).getContent());
        assertEquals("user", calls.get(0).get(1).getRole());
        assertEquals("你好", calls.get(0).get(1).getContent());

        List<ChatMessage> last = mock.lastReceivedCall();
        assertNotNull(last);
        assertEquals(2, last.size());
    }

    @Test
    @DisplayName("函数式响应：根据消息动态生成")
    void functionResponder() {
        MockLlmClient mock = new MockLlmClient(messages -> {
            String userText = messages.get(messages.size() - 1).getContent();
            return "{\"thought\":\"回显\",\"tool_call\":null,\"final_answer\":\"" + userText + "\"}";
        });

        String out = mock.chat(List.of(ChatMessage.system("s"), ChatMessage.user("hello")), "[]");
        assertTrue(out.contains("hello"));

        LlmResponse parsed = new OutputParser().parse(out);
        assertEquals("hello", parsed.getFinalAnswer());
        assertTrue(mock.receivedCalls().get(0).size() == 2);
    }
}