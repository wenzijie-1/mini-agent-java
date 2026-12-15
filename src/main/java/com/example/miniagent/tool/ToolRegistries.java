package com.example.miniagent.tool;

/**
 * 工具装配入口：后续 Step（循环、CLI、运行时）直接调 ToolRegistries.defaultRegistry() 即可拿到配好的注册表。
 */
public final class ToolRegistries {

    private ToolRegistries() {
        // 工具类，禁止实例化
    }

    /** 一次性注册本步的 4 个工具，注册顺序即清单顺序（稳定、便于断言）。 */
    public static ToolRegistry factory() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new CalculatorTool());
        registry.register(new SearchTool());
        registry.register(new WeatherTool());
        registry.register(new TodoTool());
        return registry;
    }

    /** factory() 的语义化别名。 */
    public static ToolRegistry defaultRegistry() {
        return factory();
    }
}