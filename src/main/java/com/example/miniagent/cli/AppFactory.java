package com.example.miniagent.cli;

import com.example.miniagent.context.ContextManager;
import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Session;
import com.example.miniagent.llm.LlmClient;
import com.example.miniagent.llm.MockLlmClient;
import com.example.miniagent.llm.OpenAiLlmClient;
import com.example.miniagent.runtime.AgentRuntime;
import com.example.miniagent.session.FileSessionStore;
import com.example.miniagent.session.InMemorySessionStore;
import com.example.miniagent.session.SessionManager;
import com.example.miniagent.session.SessionStore;
import com.example.miniagent.tool.Tool;
import com.example.miniagent.tool.ToolRegistries;
import com.example.miniagent.tool.ToolRegistry;
import com.example.miniagent.trace.TraceLogger;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 配置装配：把 llm / tool / session / context / trace / runtime 五大件拼成一个可运行的 AgentRuntime。
 * 本类只依赖各包的公开契约，不改动任何既有类。
 */
public final class AppFactory {

    /** 交接块约定 9：会话默认 userId。 */
    public static final String DEFAULT_USER_ID = "user-default";

    /** 默认注册表里待办工具的名字（实测注册表含 calculator, search, weather, todo）。 */
    public static final String TODO_TOOL_NAME = "todo";

    /**
     * TodoTool 的参数级隔离键名。
     * 现默认 null：走「每个 sessionId 一个独立工具实例」的实例级隔离。
     * 若你的 TodoTool 支持 scopeKey 参数，把这里改成 "scopeKey"。
     */
    public static final String TODO_SCOPE_KEY_NAME = null;

    /** 会话文件存储目录（实测落在项目根 D:\...\mini-agent\sessions）。 */
    private static final String SESSION_DIR = "./sessions";

    /**
     * mock 演示脚本，按「多窗口演示」的 LLM 调用顺序排列，共 8 条。
     * 每次工具类输入消耗 2 条：先 tool_call、后 final_answer。
     */
    private static final List<String> DEMO_SCRIPTS = List.of(
            // 1) 窗口1「帮我查一下上海天气」第 1 轮：选择调用 weather
            "{\"thought\":\"需要实时天气，调用 weather\",\"tool_call\":{\"name\":\"weather\",\"arguments\":{\"city\":\"上海\"}},\"final_answer\":null}",
            // 2) 窗口1 第 2 轮：给出最终答案
            "{\"thought\":\"拿到天气结果\",\"tool_call\":null,\"final_answer\":\"上海今天晴，25~31℃，东南风 3 级，适合出行。\"}",
            // 3) 窗口1「记个待办：写周报」第 1 轮：调用 todo
            "{\"thought\":\"用户要记待办，调用 todo\",\"tool_call\":{\"name\":\"todo\",\"arguments\":{\"action\":\"add\",\"content\":\"写周报\"}},\"final_answer\":null}",
            // 4) 窗口1 第 2 轮：最终答案
            "{\"thought\":\"待办已记录\",\"tool_call\":null,\"final_answer\":\"已记录待办：写周报。\"}",
            // 5) 窗口2「帮我写周报大纲」：直接回答，不调工具
            "{\"thought\":\"创作类请求，直接回答\",\"tool_call\":null,\"final_answer\":\"周报大纲：1. 本周完成事项；2. 关键数据；3. 风险与阻塞；4. 下周计划。\"}",
            // 6) 窗口2「记个待办：开会」第 1 轮：调用 todo
            "{\"thought\":\"记待办，调用 todo\",\"tool_call\":{\"name\":\"todo\",\"arguments\":{\"action\":\"add\",\"content\":\"开会\"}},\"final_answer\":null}",
            // 7) 窗口2 第 2 轮：最终答案
            "{\"thought\":\"待办已记录\",\"tool_call\":null,\"final_answer\":\"已记录待办：开会。\"}",
            // 8) 切回窗口1「我刚才记了什么待办？」
            "{\"thought\":\"在当前会话内查询待办\",\"tool_call\":null,\"final_answer\":\"你在本窗口记的待办是：写周报。\"}"
    );

    private AppFactory() {
    }

    /** 卡片要求的入口：只返回 runtime。 */
    public static AgentRuntime build() {
        return buildApp().runtime();
    }

    /** CLI 需要拿到 SessionManager / TraceLogger 才能实现 :list/:switch/:history/:trace。 */
    public static App buildApp() {
        AgentConfig config = AgentConfig.loadFromProperties();
        ToolRegistry toolRegistry = buildToolRegistry();
        SessionManager sessions = new SessionManager(buildSessionStore());
        ContextManager contextManager = new ContextManager(config);
        TraceLogger traceLogger = new TraceLogger();
        LlmClient llmClient = buildLlmClient(config);

        // 主构造器参数顺序严格按交接块硬约束 4
        AgentRuntime runtime = new AgentRuntime(
                llmClient, toolRegistry, sessions, contextManager, traceLogger, config);

        System.out.println("[启动] model = " + config.getModel() + " | baseUrl = " + config.getBaseUrl());
        System.out.println("[启动] 已注册工具 = " + String.join(", ", toolRegistry.toolNames()));
        System.out.println("[启动] 默认 userId = " + DEFAULT_USER_ID
                + "（当前会话 id 由 CLI 进入循环前创建并打印）");

        return new App(runtime, sessions, contextManager, traceLogger, config, toolRegistry, llmClient);
    }

    /**
     * 工具注册表：以 ToolRegistries.defaultRegistry() 为工具来源，
     * 除 todo 之外的 3 个工具原样搬入新注册表，todo 换成 SessionScopedTodoTool 包装实例。
     */
    private static ToolRegistry buildToolRegistry() {
        ToolRegistry defaults = ToolRegistries.defaultRegistry();
        ToolRegistry registry = new ToolRegistry();

        Tool todoPrototype = null;
        for (String toolName : defaults.toolNames()) {
            Tool tool = defaults.find(toolName).orElse(null);
            if (tool == null) {
                continue;
            }
            if (TODO_TOOL_NAME.equals(toolName)) {
                todoPrototype = tool;
            } else {
                registry.register(tool);
            }
        }

        if (todoPrototype == null) {
            System.out.println("[警告] 默认注册表中未找到工具 " + TODO_TOOL_NAME
                    + "，待办场景不可用（隔离包装未注册）");
            return registry;
        }

        // 每个会话一个独立的 todo 工具实例 —— 待办数据天然按 sessionId 隔离
        Supplier<Tool> todoFactory = () ->
                ToolRegistries.defaultRegistry().find(TODO_TOOL_NAME).orElse(null);
        registry.register(new SessionScopedTodoTool(todoPrototype, todoFactory, TODO_SCOPE_KEY_NAME));
        return registry;
    }

    /** 文件会话存储，构造/探测失败则回退内存存储。 */
    private static SessionStore buildSessionStore() {
        try {
            SessionStore store = new FileSessionStore(SESSION_DIR);
            store.listByUser(DEFAULT_USER_ID);   // 探测一次读写，确认目录可用
            System.out.println("[启动] 会话存储 = FileSessionStore(" + SESSION_DIR + ")");
            return store;
        } catch (RuntimeException e) {
            System.out.println("[警告] 文件会话存储不可用，回退内存存储：" + e.getMessage());
            return new InMemorySessionStore();
        }
    }

    /** apiKey 为空或等于 mock 时使用 MockLlmClient，否则用真实客户端。 */
    private static LlmClient buildLlmClient(AgentConfig config) {
        String apiKey = config.getApiKey();
        boolean useMock = apiKey == null || apiKey.isBlank() || "mock".equalsIgnoreCase(apiKey.trim());
        if (useMock) {
            System.out.println("[启动] LLM = MockLlmClient（脚本 " + DEMO_SCRIPTS.size() + " 条）");
            return MockLlmClient.scripted(DEMO_SCRIPTS.toArray(new String[0]));
        }
        System.out.println("[启动] LLM = OpenAiLlmClient");
        return new OpenAiLlmClient(config);
    }

    /** 装配结果容器：把 CLI 需要的各组件一并暴露出来。 */
    public static final class App {

        private final AgentRuntime runtime;
        private final SessionManager sessions;
        private final ContextManager contextManager;
        private final TraceLogger traceLogger;
        private final AgentConfig config;
        private final ToolRegistry toolRegistry;
        private final LlmClient llmClient;

        App(AgentRuntime runtime,
            SessionManager sessions,
            ContextManager contextManager,
            TraceLogger traceLogger,
            AgentConfig config,
            ToolRegistry toolRegistry,
            LlmClient llmClient) {
            this.runtime = runtime;
            this.sessions = sessions;
            this.contextManager = contextManager;
            this.traceLogger = traceLogger;
            this.config = config;
            this.toolRegistry = toolRegistry;
            this.llmClient = llmClient;
        }

        public AgentRuntime runtime() {
            return runtime;
        }

        public SessionManager sessions() {
            return sessions;
        }

        public ContextManager contextManager() {
            return contextManager;
        }

        public TraceLogger traceLogger() {
            return traceLogger;
        }

        public AgentConfig config() {
            return config;
        }

        public ToolRegistry toolRegistry() {
            return toolRegistry;
        }

        public LlmClient llmClient() {
            return llmClient;
        }

        /**
         * :new <userId> —— 总是产生一个新会话。
         * ★ 修正：SessionManager.getOrCreate(sessionId, userId) 的第 1 个参数是 sessionId，
         *   所以要自己造一个唯一 sessionId 传进去，不能把 userId 当 sessionId。
         */
        public Session newSession(String userId) {
            String sessionId = "s-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            return sessions.getOrCreate(sessionId, userId);
        }

        /** 启动时续接该用户最近创建的会话；没有则新建。 */
        public Session openDefaultSession(String userId) {
            List<Session> existing = sessions.listByUser(userId);
            if (existing == null || existing.isEmpty()) {
                return newSession(userId);
            }
            Session latest = existing.get(0);
            for (Session s : existing) {
                // getCreatedAt() 返回 long；若你本机不是数值类型，直接换成
                // return existing.get(existing.size() - 1);
                if (s.getCreatedAt() > latest.getCreatedAt()) {
                    latest = s;
                }
            }
            return latest;
        }
    }
}