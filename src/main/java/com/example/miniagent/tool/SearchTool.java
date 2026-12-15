package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 搜索工具（离线 mock）。
 * 输出结构稳定：命中返回若干 "标题 - 摘要" 行，未命中固定返回 "未找到相关结果"。
 * 约定：本工具永不抛异常（即使参数缺失/类型不对，也返回可读文本）。
 */
public class SearchTool implements Tool {

    private static final int DEFAULT_TOP_N = 3;

    /** key = 标题，value = 摘要。稳定顺序，便于结果可复现。 */
    private static final Map<String, String> MOCK_INDEX = new LinkedHashMap<>();

    static {
        MOCK_INDEX.put("Java 语言简介",
                "Java 是一种跨平台的面向对象编程语言，运行在 JVM 上，广泛用于服务端与 Android 开发。");
        MOCK_INDEX.put("Java 并发编程·线程池",
                "线程池通过复用线程降低创建销毁开销，核心参数有 corePoolSize、maximumPoolSize、工作队列与拒绝策略。");
        MOCK_INDEX.put("Agent 智能体概述",
                "Agent 是能感知输入、自主决策并调用工具完成任务的程序，最小实现包含主循环、工具注册表与大模型决策。");
        MOCK_INDEX.put("Agent 工具调用协议",
                "把工具的名称、描述与参数 Schema 交给模型，模型输出 JSON 形式的 tool_call，运行时再按名字找到工具执行。");
        MOCK_INDEX.put("天气与出行建议",
                "天气指某地区短时间的大气状态，包含温度、湿度、风力等要素，出行前建议查看实时预报。");
        MOCK_INDEX.put("Maven 构建工具",
                "Maven 用 pom.xml 描述依赖与构建生命周期，常用命令有 mvn clean、mvn test、mvn package。");
        MOCK_INDEX.put("LLM 大语言模型",
                "LLM 通过海量文本预训练获得语言能力，可用提示词约束其输出结构化 JSON，便于程序解析与调度。");
    }

    @Override
    public String name() {
        return "search";
    }

    @Override
    public String description() {
        return "搜索公开信息（当前为离线 mock 数据）";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // ---- 属性：query（必填） ----
        Map<String, Object> queryProp = new LinkedHashMap<>();
        queryProp.put("type", "string");
        queryProp.put("description", "搜索关键词，例如 Java、Agent、天气");

        // ---- 属性：topN（可选，默认 3） ----
        Map<String, Object> topNProp = new LinkedHashMap<>();
        topNProp.put("type", "integer");
        topNProp.put("description", "返回条数上限，默认 3");
        topNProp.put("default", DEFAULT_TOP_N);

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", queryProp);
        properties.put("topN", topNProp);

        // ---- 顶层 Schema ----
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("query"));
        return schema;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) throws ToolException {
        long start = System.currentTimeMillis();

        Object rawQuery = (arguments == null) ? null : arguments.get("query");
        String query = (rawQuery == null) ? "" : String.valueOf(rawQuery).trim();
        int topN = resolveTopN(arguments == null ? null : arguments.get("topN"));

        if (query.isEmpty()) {
            return ToolResult.ok("未找到相关结果", System.currentTimeMillis() - start);
        }

        String q = query.toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<>();
        for (Map.Entry<String, String> entry : MOCK_INDEX.entrySet()) {
            String key = entry.getKey();
            if (matches(key, entry.getValue(), q)) {
                hits.add(key + " - " + entry.getValue());
                if (hits.size() >= topN) {
                    break;
                }
            }
        }

        long latency = System.currentTimeMillis() - start;
        if (hits.isEmpty()) {
            return ToolResult.ok("未找到相关结果", latency);
        }
        return ToolResult.ok(String.join("\n", hits), latency);
    }

    /** 三级放宽匹配：标题含查询 / 查询含标题 / 标题拆词后命中查询。 */
    private boolean matches(String title, String summary, String queryLower) {
        String titleLower = title.toLowerCase(Locale.ROOT);
        if (titleLower.contains(queryLower) || queryLower.contains(titleLower)) {
            return true;
        }
        if (summary.toLowerCase(Locale.ROOT).contains(queryLower)) {
            return true;
        }
        for (String keyword : titleLower.split("[\\s·\\p{Punct}]+")) {
            if (keyword.length() >= 2 && queryLower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** topN 容错：缺失/非法/非正数一律回退到默认 3。 */
    private int resolveTopN(Object raw) {
        if (raw == null) {
            return DEFAULT_TOP_N;
        }
        if (raw instanceof Number number) {
            int v = number.intValue();
            return v <= 0 ? DEFAULT_TOP_N : v;
        }
        try {
            int v = Integer.parseInt(String.valueOf(raw).trim());
            return v <= 0 ? DEFAULT_TOP_N : v;
        } catch (NumberFormatException e) {
            return DEFAULT_TOP_N;
        }
    }
}