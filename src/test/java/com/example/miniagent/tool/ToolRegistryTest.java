package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("TC1 工具注册与 Schema")
class ToolRegistryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 实测注册表内容：calculator, search, weather, todo（原定义里的 read_docs 不存在）。 */
    private static final List<String> EXPECTED_NAMES = List.of("calculator", "search", "weather", "todo");

    @Test
    @DisplayName("默认注册表含 4 个工具，名称与清单一致")
    void default_registry_has_four_tools() {
        ToolRegistry registry = ToolRegistries.defaultRegistry();
        assertNotNull(registry.toolNames());
        assertEquals(4, registry.toolNames().size(),
                "默认注册表应有 4 个工具，实际：" + registry.toolNames());
        assertTrue(registry.toolNames().containsAll(EXPECTED_NAMES),
                "工具名应包含 " + EXPECTED_NAMES + "，实际：" + registry.toolNames());
        assertEquals(4, registry.listSpecs().size(), "listSpecs 应有 4 项");
    }

    @Test
    @DisplayName("toLlmSchemaJson 是合法 JSON 数组，每项含 name/description/parameters")
    void schema_json_is_well_formed() throws Exception {
        ToolRegistry registry = ToolRegistries.defaultRegistry();
        String json = registry.toLlmSchemaJson();
        assertNotNull(json, "toLlmSchemaJson 不应返回 null");

        JsonNode root = MAPPER.readTree(json);
        assertTrue(root.isArray(), "工具 Schema 应为 JSON 数组，实际：" + json);
        assertEquals(4, root.size(), "Schema 数组应有 4 项");

        for (JsonNode node : root) {
            assertTrue(node.hasNonNull("name"), "缺少 name 字段：" + node);
            assertTrue(node.hasNonNull("description"), "缺少 description 字段：" + node);
            assertTrue(node.has("parameters"), "缺少 parameters 字段：" + node);
            assertTrue(EXPECTED_NAMES.contains(node.get("name").asText()),
                    "出现未预期的工具名：" + node.get("name").asText());
        }

        // 方便一次性核对 4 个工具的真实参数键名（TC2/TC3/TC8 都要用到）
        System.out.println("[TC1] 实际工具 Schema = " + json);
    }

    @Test
    @DisplayName("find 未注册工具返回 Optional.empty()")
    void find_unknown_tool_returns_empty() {
        ToolRegistry registry = ToolRegistries.defaultRegistry();
        Optional<Tool> found = registry.find("no-such-tool");
        assertNotNull(found, "find 应返回 Optional，而不是 null");
        assertTrue(found.isEmpty(), "未注册工具应返回 Optional.empty()");
    }

    @Test
    @DisplayName("把默认 4 个工具注册进新注册表后，toolNames/listSpecs 均为 4")
    void re_register_four_tools_into_fresh_registry() {
        ToolRegistry defaults = ToolRegistries.defaultRegistry();
        ToolRegistry registry = new ToolRegistry();

        for (String name : defaults.toolNames()) {
            Tool tool = defaults.find(name).orElseThrow(
                    () -> new AssertionError("默认注册表声明了 " + name + " 却 find 不到"));
            registry.register(tool);
        }

        assertEquals(4, registry.toolNames().size());
        assertEquals(4, registry.listSpecs().size());
        assertEquals("calculator", registry.find("calculator").orElseThrow().name());
    }

    @Test
    @DisplayName("重复注册同名工具抛 IllegalArgumentException")
    void duplicate_registration_throws() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(dummyTool("dup-tool"));
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(dummyTool("dup-tool")),
                "★ 若这里没抛异常，说明 register 是静默覆盖，见缺陷清单 #2");
    }

    @Test
    @DisplayName("register(null) 不应被静默接受")
    void register_null_is_rejected() {
        ToolRegistry registry = new ToolRegistry();
        assertThrows(RuntimeException.class, () -> registry.register(null));
        assertDoesNotThrow(() -> registry.find("whatever"));
    }

    // ------------------------------------------------------------------ 测试替身

    private static Tool dummyTool(String name) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "TC1 测试用替身工具";
            }

            @Override
            public Map<String, Object> parametersSchema() {
                Map<String, Object> schema = new java.util.LinkedHashMap<>();
                schema.put("type", "object");
                schema.put("properties", new java.util.LinkedHashMap<String, Object>());
                return schema;
            }

            @Override
            public ToolResult execute(Map<String, Object> arguments) throws ToolException {
                throw new ToolException("测试替身工具不应被真正调用");
            }
        };
    }
}