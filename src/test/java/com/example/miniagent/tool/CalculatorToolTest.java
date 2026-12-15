package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;
import com.example.miniagent.testsupport.TestAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC2 CalculatorTool 正确性与异常")
class CalculatorToolTest {

    /** 已由结构化日志确认：calculator 的参数键名是 expression。 */
    private static final String EXPRESSION = "expression";

    private final CalculatorTool calculator = new CalculatorTool();

    @Nested
    @DisplayName("正常表达式")
    class ValidExpressions {

        @Test
        @DisplayName("(12+8)*3 = 60")
        void group_and_multiply() throws ToolException {
            assertValue("(12+8)*3", "60");
        }

        @Test
        @DisplayName("2+3*4 = 14（乘除优先）")
        void precedence() throws ToolException {
            assertValue("2+3*4", "14");
        }

        @Test
        @DisplayName("-5+3 = -2（支持负数）")
        void negative_number() throws ToolException {
            assertValue("-5+3", "-2");
        }

        @Test
        @DisplayName("5*7 = 35（与日志样例一致）")
        void log_sample() throws ToolException {
            assertValue("5*7", "35");
        }
    }

    @Nested
    @DisplayName("非法表达式")
    class InvalidExpressions {

        @Test
        @DisplayName("除零被拒")
        void divide_by_zero() {
            assertRejected("1/0");
        }

        @Test
        @DisplayName("空表达式被拒")
        void empty_expression() {
            assertRejected("");
        }

        @Test
        @DisplayName("非法字符 1+a 被拒")
        void illegal_character() {
            assertRejected("1+a");
        }

        @Test
        @DisplayName("括号不匹配被拒")
        void unbalanced_parentheses() {
            assertRejected("(1+2");
        }
    }

    // ------------------------------------------------------------------ 断言辅助

    private void assertValue(String expression, String expected) throws ToolException {
        ToolResult result = calculator.execute(Map.of(EXPRESSION, expression));
        assertNotNull(result, "ToolResult 不应为 null");
        assertTrue(TestAccess.okOf(result), "表达式 " + expression + " 应执行成功");
        String output = TestAccess.outputOf(result);
        assertNotNull(output, "ToolResult 输出不应为 null");
        // ★ 若 CalculatorTool 返回纯数字，可把 contains 收紧为 assertEquals(expected, output.trim())
        assertTrue(output.contains(expected),
                "表达式 " + expression + " 期望输出包含 " + expected + "，实际：" + output);
    }

    /**
     * 宽容判定“被拒”：抛 ToolException，或返回一个非成功 ToolResult，都算通过。
     * 这样无论生产代码用哪种风格表达失败，用例都成立。
     */
    private void assertRejected(String expression) {
        boolean rejected;
        try {
            ToolResult result = calculator.execute(Map.of(EXPRESSION, expression));
            rejected = !TestAccess.okOf(result);
            if (!rejected) {
                assertFalse(TestAccess.outputOf(result) == null && false);
            }
        } catch (ToolException e) {
            rejected = true;
        }
        assertTrue(rejected, "表达式 \"" + expression + "\" 应被判为非法（抛 ToolException 或返回失败结果）");
    }
}