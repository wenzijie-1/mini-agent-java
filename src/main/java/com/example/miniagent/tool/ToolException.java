package com.example.miniagent.tool;

/**
 * 工具层可预期异常：参数缺失、表达式非法、除零、未知 action 等。
 * 继承 RuntimeException，避免每层方法都写 throws；仍保留 throws 声明让调用方一眼看到风险。
 */
public class ToolException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ToolException(String message) {
        super(message);
    }

    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}