package com.example.miniagent.cli;

import com.example.miniagent.domain.ToolResult;
import com.example.miniagent.tool.Tool;
import com.example.miniagent.tool.ToolException;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 待办工具的会话隔离包装（新增类，不改动 tool 包）。
 * 按当前 sessionId 惰性创建一个独立的内层 Tool 实例，各会话待办互不可见。
 */
public final class SessionScopedTodoTool implements Tool {

    private static final ThreadLocal<String> CURRENT_SESSION_ID = new ThreadLocal<>();
    private static final String FALLBACK_SCOPE = "__no_session__";

    private final Tool prototype;
    private final Supplier<Tool> delegateFactory;
    private final String scopeKeyName;
    private final Map<String, Tool> delegateBySession = new ConcurrentHashMap<>();

    public SessionScopedTodoTool(Tool prototype, Supplier<Tool> delegateFactory, String scopeKeyName) {
        this.prototype = Objects.requireNonNull(prototype, "prototype 不能为空");
        this.delegateFactory = Objects.requireNonNull(delegateFactory, "delegateFactory 不能为空");
        this.scopeKeyName = scopeKeyName;
    }

    /** 由 Main 在调用 runtime.run 之前调用。 */
    public static void setCurrentSessionId(String sessionId) {
        CURRENT_SESSION_ID.set(sessionId);
    }

    /** 由 Main 在 finally 中调用。 */
    public static void clearCurrentSession() {
        CURRENT_SESSION_ID.remove();
    }

    /** 便于排查：当前线程绑定的 sessionId。 */
    public static String currentSessionId() {
        return CURRENT_SESSION_ID.get();
    }

    @Override
    public String name() {
        return prototype.name();
    }

    @Override
    public String description() {
        return prototype.description();
    }

    // ★ 修正点1：返回类型必须与 tool.Tool 一致（报错提示实际为 Map<String,Object>）。
    //   若你本机 Tool 里这个方法的返回类型是 ToolSpec / JsonNode，把这里和上面的 import 一起改掉即可。
    @Override
    public Map<String, Object> parametersSchema() {
        return prototype.parametersSchema();
    }

    // ★ 修正点2：execute 返回 ToolResult，不再是 String。
    @Override
    public ToolResult execute(Map<String, Object> arguments) throws ToolException {
        String sessionId = CURRENT_SESSION_ID.get();
        if (sessionId == null || sessionId.isBlank()) {
            sessionId = FALLBACK_SCOPE;
        }
        final String scope = sessionId;

        Tool delegate = delegateBySession.computeIfAbsent(scope, key -> delegateFactory.get());
        if (delegate == null) {
            throw new ToolException("待办工具在当前会话不可用：" + scope);
        }

        Map<String, Object> args = arguments == null ? new HashMap<>() : new HashMap<>(arguments);
        if (scopeKeyName != null && !scopeKeyName.isBlank()) {
            args.put(scopeKeyName, scope);
        }
        return delegate.execute(args);
    }
}