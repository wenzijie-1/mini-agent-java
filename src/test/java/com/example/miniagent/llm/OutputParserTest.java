package com.example.miniagent.llm;

import com.example.miniagent.testsupport.TestAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC4 OutputParser 输出解析")
class OutputParserTest {

    // ★ 若 OutputParser 是接口，把下面这行换成它的实现类（例如 new JacksonOutputParser()）
    private final OutputParser parser = new OutputParser();

    @Test
    @DisplayName("标准 JSON：解析出 thought 与 toolCall.name")
    void standard_json() {
        String json = """
                {"thought":"需要计算","tool_call":{"name":"calculator","arguments":{"expression":"1+1"}},"final_answer":null}
                """.strip();

        LlmResponse response = parser.parse(json);
        assertNotNull(response);
        assertEquals("需要计算", TestAccess.thoughtOf(response));

        Object toolCall = TestAccess.toolCallOf(response);
        assertNotNull(toolCall, "tool_call 不应为 null");
        assertEquals("calculator", TestAccess.toolCallNameOf(toolCall));
        assertEquals("1+1", TestAccess.toolCallArgsOf(toolCall).get("expression"));
    }

    @Test
    @DisplayName("```json 围栏包裹可正常解析")
    void fenced_json() {
        String text = """
                ```json
                {"thought":"带围栏","tool_call":null,"final_answer":"围栏里的答案"}
                ```
                """.strip();

        LlmResponse response = parser.parse(text);
        assertEquals("带围栏", TestAccess.thoughtOf(response));
        assertEquals("围栏里的答案", TestAccess.finalAnswerOf(response));
        assertNull(TestAccess.toolCallOf(response), "无工具调用时 toolCall 应为 null");
    }

    @Test
    @DisplayName("前后有多余文字时可截取解析")
    void json_with_surrounding_text() {
        String text = "好的，我来解析一下：{\"thought\":\"截取\",\"tool_call\":null,\"final_answer\":\"被截取的答案\"} 以上。";

        LlmResponse response = parser.parse(text);
        assertEquals("截取", TestAccess.thoughtOf(response));
        assertEquals("被截取的答案", TestAccess.finalAnswerOf(response));
    }

    @Test
    @DisplayName("仅 final_answer 时 toolCall 为 null")
    void final_answer_only() {
        LlmResponse response = parser.parse(
                "{\"thought\":\"直接回答\",\"tool_call\":null,\"final_answer\":\"你好\"}");
        assertNull(TestAccess.toolCallOf(response));
        assertEquals("你好", TestAccess.finalAnswerOf(response));
    }

    @Test
    @DisplayName("非法字符串抛 LlmException")
    void invalid_input_throws() {
        assertThrows(LlmException.class, () -> parser.parse("这不是JSON"));
        assertThrows(LlmException.class, () -> parser.parse(""));
    }

    @Test
    @DisplayName("tool_call 缺 arguments 时返回空 Map")
    void missing_arguments_yields_empty_map() {
        LlmResponse response = parser.parse(
                "{\"thought\":\"缺参数\",\"tool_call\":{\"name\":\"weather\"},\"final_answer\":null}");

        Object toolCall = TestAccess.toolCallOf(response);
        assertNotNull(toolCall);
        Map<String, Object> args = TestAccess.toolCallArgsOf(toolCall);
        assertNotNull(args, "arguments 不应为 null");
        assertTrue(args.isEmpty(), "缺 arguments 时应返回空 Map，实际：" + args);
    }
}