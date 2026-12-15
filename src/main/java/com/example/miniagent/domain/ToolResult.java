// 文件：src/main/java/com/example/miniagent/domain/ToolResult.java
package com.example.miniagent.domain;

/**
 * 一次工具执行的结果：成功标记 + 输出 / 错误 + 耗时。
 */
public class ToolResult {

    private boolean success;
    private String output;
    private String error;
    private long latencyMs;

    /** 无参构造：供 Jackson 反序列化使用。 */
    public ToolResult() {
    }

    /** 全参构造。 */
    public ToolResult(boolean success, String output, String error, long latencyMs) {
        this.success = success;
        this.output = output;
        this.error = error;
        this.latencyMs = latencyMs;
    }

    // ==================== 静态工厂 ====================

    /** 成功结果。 */
    public static ToolResult ok(String output, long latencyMs) {
        return new ToolResult(true, output, null, latencyMs);
    }

    /** 失败结果。 */
    public static ToolResult fail(String error, long latencyMs) {
        return new ToolResult(false, null, error, latencyMs);
    }

    // ==================== getter / setter ====================

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public String getOutput() {
        return output;
    }

    public void setOutput(String output) {
        this.output = output;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(long latencyMs) {
        this.latencyMs = latencyMs;
    }

    @Override
    public String toString() {
        return "ToolResult{success=" + success + ", output='" + output
                + "', error='" + error + "', latencyMs=" + latencyMs + '}';
    }
}