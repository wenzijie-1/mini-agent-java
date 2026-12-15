package com.example.miniagent.trace;

import com.example.miniagent.domain.TraceRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Trace 与分级日志能力（Step 6）。
 *
 * 设计要点（与交接块硬约束一一对应）：
 * 1) 一次工具调用 = 一条 TraceRecord，status 取值只有 success / error；
 * 2) all() 返回不可变副本，外部改不动内部状态；
 * 3) logTurn(...) 只输出日志并写入独立的 turns 列表，绝不进入 traces / all()，
 *    保证 AgentRuntimeTest 里 T7「恰好 2 条」的断言稳定；
 *    决策记录的表示方式选用「内部 TurnLog 结构」，
 *    不使用 toolName="__TURN__" 混进 TraceRecord（该方案会污染 all()，已否决）；
 * 4) traceId 仅在为空时补全为 UUID 前 8 位，调用方已填的值不会被覆盖。
 *
 * 日志格式（逐字固定，字段顺序不得调整）：
 * 成功 [TRACE] sessionId=s1 turn=2 tool=calculator args={"expression":"5*7"} status=success latency=3ms result=35
 * 失败 [TRACE] sessionId=s1 turn=2 tool=calculator args={} status=error error="除零错误" result=
 * 轮次 [TURN] sessionId=s1 turn=2 decision=CALL_TOOL reason=模型选择调用 calculator
 */
public class TraceLogger {

    private static final Logger log = LoggerFactory.getLogger(TraceLogger.class);

    /** 工具调用记录：all() 的数据源。 */
    private final List<TraceRecord> traces = new CopyOnWriteArrayList<>();

    /** 轮次决策记录：故意与 all() 隔离，只进这里。 */
    private final List<TurnLog> turns = new CopyOnWriteArrayList<>();

    private final ObjectMapper mapper = new ObjectMapper();

    public TraceLogger() {
        log.debug("[INIT] TraceLogger 已创建 traces=0 turns=0");
    }

    // ==================== 写入 ====================

    /**
     * 记录一次工具调用。同时补全缺省字段并输出一行结构化日志。
     */
    public void logTrace(TraceRecord record) {
        if (record == null) {
            log.warn("[TRACE] record=null status=error error=\"入参 TraceRecord 为 null\" result=");
            return;
        }

        // 补全默认值：只在为空时生成，保留调用方已填的 traceId
        if (isBlank(record.getTraceId())) {
            record.setTraceId(newTraceId());
        }
        if (record.getTimestamp() <= 0L) {
            record.setTimestamp(System.currentTimeMillis());
        }
        if (isBlank(record.getStatus())) {
            record.setStatus("success");
        }

        boolean failed = "error".equalsIgnoreCase(record.getStatus());

        StringBuilder line = new StringBuilder(128);
        line.append("[TRACE] sessionId=").append(nullToDash(record.getSessionId()))
                .append(" turn=").append(record.getTurn())
                .append(" tool=").append(nullToDash(record.getToolName()))
                .append(" args=").append(argsToJson(record.getArgs()))
                .append(" status=").append(record.getStatus())
                .append(" latency=").append(record.getLatencyMs()).append("ms");
        if (failed) {
            line.append(" error=").append(quote(record.getError()));
        }
        line.append(" result=").append(oneLine(record.getResult()));

        if (failed) {
            // 工具失败 → WARN
            log.warn(line.toString());
        } else {
            // 工具成功 → INFO
            log.info(line.toString());
        }

        traces.add(record);
    }

    /**
     * 记录一轮循环决策。只打日志 + 写独立 turns 列表，不进 all()。
     * decision 取值：DIRECT_REPLY / CALL_TOOL / CONTINUE / STOP（交接块约束 5）。
     */
    public void logTurn(String sessionId, int turn, String decision, String reason) {
        long now = System.currentTimeMillis();
        log.info("[TURN] sessionId={} turn={} decision={} reason={}",
                nullToDash(sessionId), turn, nullToDash(decision), nullToDash(reason));
        turns.add(new TurnLog(sessionId, turn, decision, reason, now));
    }

    // ---------- 以下三个为分级日志出口（新增，不改原签名）；不写任何内存列表 ----------

    /** 解析异常 → ERROR。供后续步骤在 OutputParser 失败次数达上限时调用。 */
    public void logParseFailure(String sessionId, int turn, String error) {
        log.error("[TURN] sessionId={} turn={} decision=STOP reason=输出解析失败 error={}",
                nullToDash(sessionId), turn, quote(error));
    }

    /** 循环超限 → ERROR。供后续步骤在 maxLoopTurns 触顶时调用。 */
    public void logLoopExceeded(String sessionId, int turn, int maxLoopTurns) {
        log.error("[TURN] sessionId={} turn={} decision=STOP reason=循环轮次超出上限 maxLoopTurns={}",
                nullToDash(sessionId), turn, maxLoopTurns);
    }

    /** context 压缩 → DEBUG。供调用方在压缩前后调用，无需修改 context 包。 */
    public void logContextCompress(String sessionId, int turn, int beforeTurns, int afterTurns, int afterChars) {
        log.debug("[CONTEXT] sessionId={} turn={} compress beforeTurns={} afterTurns={} afterChars={}",
                nullToDash(sessionId), turn, beforeTurns, afterTurns, afterChars);
    }

    // ==================== 查询 ====================

    /** 全部工具调用记录（不可变副本）。 */
    public List<TraceRecord> all() {
        return Collections.unmodifiableList(new ArrayList<>(traces));
    }

    /** 按会话过滤工具调用记录。 */
    public List<TraceRecord> bySession(String sessionId) {
        List<TraceRecord> copy = new ArrayList<>();
        for (TraceRecord r : traces) {
            if (r != null && equalsSafe(sessionId, r.getSessionId())) {
                copy.add(r);
            }
        }
        return Collections.unmodifiableList(copy);
    }

    /** 按 status 统计条数（忽略大小写）。 */
    public long countByStatus(String status) {
        long count = 0L;
        for (TraceRecord r : traces) {
            if (r != null && r.getStatus() != null && r.getStatus().equalsIgnoreCase(status)) {
                count++;
            }
        }
        return count;
    }

    /** 全部轮次决策记录（不可变副本）。 */
    public List<TurnLog> allTurns() {
        return Collections.unmodifiableList(new ArrayList<>(turns));
    }

    /** 按会话过滤轮次决策记录（T4 的查询面）。 */
    public List<TurnLog> turnsBySession(String sessionId) {
        List<TurnLog> copy = new ArrayList<>();
        for (TurnLog t : turns) {
            if (t != null && equalsSafe(sessionId, t.getSessionId())) {
                copy.add(t);
            }
        }
        return Collections.unmodifiableList(copy);
    }

    // ==================== 导出 ====================

    /**
     * 把当前 traces 快照序列化为 JSON 文件（Map 字段走 Jackson 默认 MapSerializer）。
     * 目录不存在会自动创建。
     */
    public void exportToJson(Path file) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        List<TraceRecord> snapshot = new ArrayList<>(traces);
        mapper.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), snapshot);
        log.debug("[EXPORT] traces 已导出 path={} count={}", file.toAbsolutePath(), snapshot.size());
    }

    // ==================== 内部结构 ====================

    /** 轮次决策记录：不属于 TraceRecord，不进 all()。 */
    public static final class TurnLog {

        private final String sessionId;
        private final int turn;
        private final String decision;
        private final String reason;
        private final long timestamp;

        public TurnLog(String sessionId, int turn, String decision, String reason, long timestamp) {
            this.sessionId = sessionId;
            this.turn = turn;
            this.decision = decision;
            this.reason = reason;
            this.timestamp = timestamp;
        }

        public String getSessionId() {
            return sessionId;
        }

        public int getTurn() {
            return turn;
        }

        public String getDecision() {
            return decision;
        }

        public String getReason() {
            return reason;
        }

        public long getTimestamp() {
            return timestamp;
        }

        @Override
        public String toString() {
            return "[TURN] sessionId=" + sessionId + " turn=" + turn
                    + " decision=" + decision + " reason=" + reason + " timestamp=" + timestamp;
        }
    }

    // ==================== 工具方法 ====================

    /** UUID 前 8 位（交接块约束 6）。 */
    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private String argsToJson(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return "{}";
        }
        try {
            return mapper.writeValueAsString(args);
        } catch (Exception e) {
            log.warn("[TRACE] args 序列化失败，降级为 toString message={}", e.getMessage());
            return oneLine(String.valueOf(args));
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean equalsSafe(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String nullToDash(String s) {
        return s == null ? "-" : s;
    }

    /** 保证一条日志占一行：换行转义为字面 \n。 */
    private static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "\\n");
    }

    /** 失败信息带引号输出，参照格式样例 error="除零错误"。 */
    private static String quote(String s) {
        if (s == null || s.isBlank()) {
            return "\"\"";
        }
        return "\"" + oneLine(s).replace("\"", "\\\"") + "\"";
    }
}