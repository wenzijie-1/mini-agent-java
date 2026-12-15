package com.example.miniagent.trace;

import com.example.miniagent.domain.TraceRecord;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Step 6 验收用例。所有断言只走 all() / 独立查询方法 / 导出文件，
 * 不去验证 logTrace、logTurn 的调用路径（骨架期那种路径会被容错 try/catch 吞掉）。
 * TraceRecord 按字段声明顺序全参构造：
 * traceId, sessionId, turn, toolName, args, result, status, latencyMs, error, timestamp
 */
class TraceLoggerTest {

    // ---------- T1 ----------

    @Test
    @DisplayName("T1 logTrace 后 all() 为 1 条，traceId/timestamp/status 已补全，且 all() 是副本")
    void t1_logTraceCompletesDefaults() {
        TraceLogger logger = new TraceLogger();
        TraceRecord record = new TraceRecord(
                null, "s1", 2, "calculator", args("expression", "5*7"), "35", null, 3L, null, 0L);

        logger.logTrace(record);

        List<TraceRecord> all = logger.all();
        assertEquals(1, all.size());

        TraceRecord saved = all.get(0);
        assertNotNull(saved.getTraceId(), "traceId 为空时应被补全");
        assertEquals(8, saved.getTraceId().length(), "traceId 应为 UUID 前 8 位");
        assertTrue(saved.getTimestamp() > 0L, "timestamp 为 0 时应补全为当前时间");
        assertEquals("success", saved.getStatus(), "status 缺省应补为 success");

        // all() 返回不可变副本：改动返回值不影响内部状态
        assertThrows(UnsupportedOperationException.class, () -> logger.all().clear());
        assertEquals(1, logger.all().size());
        assertNotEquals(null, logger.bySession("s1").get(0).getTraceId());
    }

    // ---------- T2 ----------

    @Test
    @DisplayName("T2 成功与失败各一条，countByStatus 分别统计为 1")
    void t2_countByStatus() {
        TraceLogger logger = new TraceLogger();

        TraceRecord ok = new TraceRecord(TraceLogger.newTraceId(), "s1", 1, "calculator",
                args("expression", "5*7"), "35", "success", 3L, null, System.currentTimeMillis());
        TraceRecord fail = new TraceRecord(TraceLogger.newTraceId(), "s1", 2, "calculator",
                args("expression", "7/0"), "", "error", 1L, "除零错误", System.currentTimeMillis());

        logger.logTrace(ok);
        logger.logTrace(fail);

        assertEquals(2, logger.all().size());
        assertEquals(1, logger.countByStatus("success"));
        assertEquals(1, logger.countByStatus("error"));
        assertEquals(0, logger.countByStatus("unknown"));
        assertEquals(1, logger.countByStatus("ERROR"), "统计应忽略大小写");
    }

    // ---------- T3 ----------

    @Test
    @DisplayName("T3 bySession 只返回指定会话的记录")
    void t3_bySessionFilters() {
        TraceLogger logger = new TraceLogger();

        logger.logTrace(new TraceRecord(null, "s1", 1, "calculator",
                args("expression", "1+1"), "2", "success", 2L, null, 0L));
        logger.logTrace(new TraceRecord(null, "s2", 1, "weather",
                args("city", "杭州"), "晴 26 度", "success", 5L, null, 0L));
        logger.logTrace(new TraceRecord(null, "s1", 2, "calculator",
                args("expression", "2+2"), "4", "success", 2L, null, 0L));

        List<TraceRecord> s1 = logger.bySession("s1");
        List<TraceRecord> s2 = logger.bySession("s2");

        assertEquals(2, s1.size());
        assertEquals(1, s2.size());
        assertEquals("calculator", s1.get(0).getToolName());
        assertEquals("calculator", s1.get(1).getToolName());
        assertEquals("weather", s2.get(0).getToolName());
        assertEquals(0, logger.bySession("not-exist").size());
    }

    // ---------- T4 ----------

    @Test
    @DisplayName("T4 logTurn 后可查询到该轮决策，且不写入 all()")
    void t4_logTurnIsQueryableButNotInAll() {
        TraceLogger logger = new TraceLogger();

        logger.logTurn("s1", 2, "CALL_TOOL", "模型选择调用 calculator");

        List<TraceLogger.TurnLog> turns = logger.turnsBySession("s1");
        assertEquals(1, turns.size());

        TraceLogger.TurnLog turn = turns.get(0);
        assertEquals("s1", turn.getSessionId());
        assertEquals(2, turn.getTurn());
        assertEquals("CALL_TOOL", turn.getDecision());
        assertEquals("模型选择调用 calculator", turn.getReason());
        assertTrue(turn.getTimestamp() > 0L);

        // 关键：决策记录不得混进 all()，否则 T7「恰好 2 条」会不稳定
        assertTrue(logger.all().isEmpty(), "logTurn 不得写入 all()");

        logger.logTurn("s2", 1, "DIRECT_REPLY", "无需工具");
        assertEquals(2, logger.allTurns().size());
        assertEquals(1, logger.turnsBySession("s1").size());
        assertEquals(1, logger.turnsBySession("s2").size());
    }

    // ---------- T5 ----------

    @Test
    @DisplayName("T5 exportToJson 生成的 JSON 可解析回等价记录，数量一致")
    void t5_exportToJsonRoundTrip(@TempDir Path tempDir) throws IOException {
        TraceLogger logger = new TraceLogger();

        logger.logTrace(new TraceRecord(TraceLogger.newTraceId(), "s1", 1, "calculator",
                args("expression", "5*7"), "35", "success", 3L, null, 0L));
        logger.logTrace(new TraceRecord(TraceLogger.newTraceId(), "s1", 2, "calculator",
                args("expression", "7/0"), "", "error", 1L, "除零错误", 0L));

        Path file = tempDir.resolve("traces.json");
        logger.exportToJson(file);
        assertTrue(Files.exists(file), "导出文件应存在");

        String json = Files.readString(file, StandardCharsets.UTF_8);
        ObjectMapper mapper = new ObjectMapper();
        List<Map<String, Object>> parsed =
                mapper.readValue(json, new TypeReference<List<Map<String, Object>>>() { });

        assertEquals(logger.all().size(), parsed.size(), "解析回的条数应与 all() 一致");

        Map<String, Object> first = parsed.get(0);
        assertEquals("s1", first.get("sessionId"));
        assertEquals("calculator", first.get("toolName"));
        assertEquals("success", first.get("status"));
        assertNotNull(first.get("traceId"));

        // Map 字段必须正确往返，不能变成空对象
        @SuppressWarnings("unchecked")
        Map<String, Object> argsBack = (Map<String, Object>) first.get("args");
        assertNotNull(argsBack, "args 字段应被反序列化为 Map");
        assertEquals("5*7", argsBack.get("expression"));

        assertEquals("error", parsed.get(1).get("status"));
        assertEquals("除零错误", parsed.get(1).get("error"));
    }

    // ---------- 公共小工具 ----------

    /** 按 "key1","value1","key2","value2" 顺序构造 Map，保持导出字段顺序稳定。 */
    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}