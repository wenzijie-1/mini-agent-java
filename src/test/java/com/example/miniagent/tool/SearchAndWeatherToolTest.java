package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;
import com.example.miniagent.testsupport.TestAccess;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC3 Search / Weather 工具")
class SearchAndWeatherToolTest {

    // ★★ 下面 4 个常量请对照 TC1 打印的 Schema 与两个工具的实际输出核对，不对就改这里 ★★
    private static final String SEARCH_QUERY_KEY = "query";
    private static final String WEATHER_CITY_KEY = "city";
    private static final String SEARCH_HIT_KEYWORD = "结果";
    private static final String SEARCH_MISS_KEYWORD = "未找到";

    private final SearchTool search = new SearchTool();
    private final WeatherTool weather = new WeatherTool();

    @Test
    @DisplayName("search 命中 Java 返回非空且包含命中提示")
    void search_hit() throws ToolException {
        String output = execute(search, Map.of(SEARCH_QUERY_KEY, "Java"), "search");
        assertNotNull(output);
        assertFalse(output.isBlank(), "命中结果不应为空");
        TestAccess.assertContainsAny(output, SEARCH_HIT_KEYWORD, "Java", "命中", "找到");
    }

    @Test
    @DisplayName("search 未命中返回未找到提示（不抛异常）")
    void search_miss() {
        String output = assertDoesNotThrow(
                () -> execute(search, Map.of(SEARCH_QUERY_KEY, "zzz-这个关键词肯定不存在-zzz"), "search"),
                "search 未命中不应抛异常");
        assertNotNull(output);
        TestAccess.assertContainsAny(output, SEARCH_MISS_KEYWORD, "没有", "未收录", "空");
    }

    @Test
    @DisplayName("weather(上海) 返回包含「上海」的文本")
    void weather_hit() throws ToolException {
        String output = execute(weather, Map.of(WEATHER_CITY_KEY, "上海"), "weather");
        assertNotNull(output);
        assertTrue(output.contains("上海"), "天气文本应包含城市名，实际：" + output);
    }

    @Test
    @DisplayName("weather 未收录城市走默认模板（不抛异常）")
    void weather_default_template() {
        String output = assertDoesNotThrow(
                () -> execute(weather, Map.of(WEATHER_CITY_KEY, "不存在的城市XYZ"), "weather"),
                "weather 未收录城市不应抛异常");
        assertNotNull(output);
        assertFalse(output.isBlank(), "默认模板不应为空");
    }

    // ------------------------------------------------------------------ 辅助

    private String execute(Tool tool, Map<String, Object> args, String toolName) throws ToolException {
        ToolResult result;
        try {
            result = tool.execute(args);
        } catch (ToolException e) {
            throw new AssertionError("调用 " + toolName + " 失败，参数键名可能不对（当前用 "
                    + args.keySet() + "）。请查 TC1 打印的 Schema 后修正常量。原因：" + e.getMessage(), e);
        }
        assertTrue(TestAccess.okOf(result), toolName + " 应返回成功结果");
        return TestAccess.outputOf(result);
    }
}