// 文件：src/main/java/com/example/miniagent/domain/TraceRecord.java
package com.example.miniagent.domain;

import java.util.Map;

/**
 * 一条工具调用轨迹：一次工具调用从入参到结果的完整快照。
 */
public class TraceRecord {

    private String traceId;
    private String sessionId;
    private int turn;
    private String toolName;
    private Map<String, Object> args;
    private String result;
    private String status;
    private long latencyMs;
    private String error;
    private long timestamp;

    /** 无参构造：供 Jackson 反序列化使用。 */
    public TraceRecord() {
    }

    /** 全参构造。 */
    public TraceRecord(String traceId, String sessionId, int turn, String toolName,
                       Map<String, Object> args, String result, String status,
                       long latencyMs, String error, long timestamp) {
        this.traceId = traceId;
        this.sessionId = sessionId;
        this.turn = turn;
        this.toolName = toolName;
        this.args = args;
        this.result = result;
        this.status = status;
        this.latencyMs = latencyMs;
        this.error = error;
        this.timestamp = timestamp;
    }

    // ==================== getter / setter ====================

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public int getTurn() {
        return turn;
    }

    public void setTurn(int turn) {
        this.turn = turn;
    }

    public String getToolName() {
        return toolName;
    }

    public void setToolName(String toolName) {
        this.toolName = toolName;
    }

    public Map<String, Object> getArgs() {
        return args;
    }

    public void setArgs(Map<String, Object> args) {
        this.args = args;
    }

    public String getResult() {
        return result;
    }

    public void setResult(String result) {
        this.result = result;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(long latencyMs) {
        this.latencyMs = latencyMs;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }

    @Override
    public String toString() {
        return "TraceRecord{traceId='" + traceId + "', sessionId='" + sessionId
                + "', turn=" + turn + ", toolName='" + toolName + "', args=" + args
                + ", result='" + result + "', status='" + status
                + "', latencyMs=" + latencyMs + ", error='" + error
                + "', timestamp=" + timestamp + '}';
    }
}