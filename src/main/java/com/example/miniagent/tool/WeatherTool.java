package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 天气查询工具（mock）。
 * 收录 北京/上海/广州/深圳，未收录城市返回默认模板（不抛异常，方便 Agent 继续对话）。
 * 参数缺失/为空时抛 ToolException，让上层循环能把错误回灌给 LLM。
 */
public class WeatherTool implements Tool {

    /** key = 城市（不含"市"字后缀），value = "天气，温度，湿度" 片段。 */
    private static final Map<String, String> MOCK_WEATHER = new LinkedHashMap<>();

    static {
        MOCK_WEATHER.put("北京", "晴，6℃，湿度 32%");
        MOCK_WEATHER.put("上海", "晴，18℃，湿度 55%");
        MOCK_WEATHER.put("广州", "多云，24℃，湿度 78%");
        MOCK_WEATHER.put("深圳", "阵雨，26℃，湿度 82%");
    }

    @Override
    public String name() {
        return "weather";
    }

    @Override
    public String description() {
        return "查询指定城市的天气（mock）";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // ---- 属性：city（必填） ----
        Map<String, Object> cityProp = new LinkedHashMap<>();
        cityProp.put("type", "string");
        cityProp.put("description", "城市名，例如 北京、上海、广州、深圳");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("city", cityProp);

        // ---- 顶层 Schema ----
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("city"));
        return schema;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) throws ToolException {
        long start = System.currentTimeMillis();

        Object raw = (arguments == null) ? null : arguments.get("city");
        String city = (raw == null) ? "" : String.valueOf(raw).trim();
        if (city.isEmpty()) {
            throw new ToolException("参数 city 不能为空");
        }

        // 兼容"上海市""深圳市"这类带后缀写法
        String key = city.endsWith("市") ? city.substring(0, city.length() - 1) : city;

        long latency = System.currentTimeMillis() - start;
        String weather = MOCK_WEATHER.get(key);
        if (weather == null) {
            return ToolResult.ok("暂无「" + key + "」的天气数据（当前为离线 mock），"
                    + "可查询城市：" + String.join("、", MOCK_WEATHER.keySet()), latency);
        }
        return ToolResult.ok(key + "：" + weather, latency);
    }
}