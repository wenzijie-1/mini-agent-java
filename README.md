# mini-agent｜从零实现的最小可用 Agent
> 验收材料索引：要求对照表 §A｜操作序列见「手工验收」｜缺陷清单见 §11｜基线 `Tests run: 78, Failures: 0, Errors: 0, Skipped: 1`
> Java 17 + Maven 的单进程 Agent（CLI + 简易 Web 演示）。核心 Agent Runtime 自行实现，
> **不依赖任何 Agent 框架**（langgraph / langchain4j / spring-ai / semantic-kernel / openhands / openclaw / PI 等一律未使用）。

---
## AI Coding提示词： 
https://ima.qq.com/share/#/ai-chat/YWxIRyCQf
## 1. 项目简介与「从零实现」的证明方式

### 1.1 它是什么

接收用户输入 → 由 LLM 依据**工具参数 Schema** 自主决定「直接回答」还是「调用工具」 → 执行工具
→ 把结果回填给 LLM → 判断「继续」还是「返回」。附带会话隔离、上下文管理、异常兜底与 trace 日志。

### 1.2 「从零实现」的五条可验证证据

1. **依赖层面**：`pom.xml` 只有 jackson-databind、slf4j-api、logback-classic、junit-jupiter（test）
   与 maven-shade-plugin。执行 `mvn dependency:tree` 可复核，**不存在任何 Agent/编排框架**。
2. **主流程自研**：四步循环全部逻辑集中在 `runtime/AgentRuntime.java` 的 `run(String, String)` 内。
3. **协议自研**：输出协议的**构造**在 `llm/OpenAiLlmClient`，**解析**在 `llm/OutputParser`，均为自写。
4. **周边自研**：`tool/ToolRegistry`、`session/SessionStore`、`context/ContextCompressor`、
   `trace/TraceLogger` 全部自写。
5. **Web 层也未引入框架**：简易前端只用 JDK 自带的 `com.sun.net.httpserver.HttpServer`
   （`cli/WebServer.java`）+ 原生 JS 单页（`resources/web/index.html`），依赖表仍然只有那四类。

> 允许使用 AI 工具辅助编码，但以上五点在仓库内可直接验证。

### 1.3 依赖清单

| 依赖 | 版本 | scope | 用途 |
|---|---|---|---|
| `com.fasterxml.jackson.core:jackson-databind` | 2.17.2 | compile | JSON 解析/生成（请求体、协议对象、会话落盘） |
| `org.slf4j:slf4j-api` | 2.0.13 | compile | 日志门面 |
| `ch.qos.logback:logback-classic` | 1.5.6 | runtime | 日志实现（`logs/agent.log`） |
| `org.junit.jupiter:junit-jupiter` | 5.10.2 | test | 单元测试 |
| `maven-shade-plugin` | 3.5.3 | build | 打可执行 fat jar |

---

## 2. 架构图

```
                    用户（IDEA 终端 / 浏览器）
                              │
                 ┌────────────┴────────────┐
                 │ cli                     │
                 │  Main（命令行）          │
                 │  WebMain + WebServer    │  ← JDK 自带 HttpServer
                 │  AppFactory（装配）      │
                 │  SessionScopedTodoTool  │  ← 给 todo 打会话标签
                 └────────────┬────────────┘
                              │ run(sessionId, input)
                              ▼
        ┌─────────────────────────────────────────┐
        │ runtime   ★核心，自研                    │
        │  AgentRuntime：装配→问LLM→决策→执行      │
        │  SimpleRouter：三值决策                  │
        └──┬─────────┬────────┬────────┬─────────┬─┘
           ▼         ▼        ▼        ▼         ▼
        ┌─────┐  ┌──────┐ ┌───────┐ ┌───────┐ ┌────────┐
        │ llm │  │ tool │ │session│ │context│ │ trace  │
        │Client│ │Registry││Manager│ │Manager│ │Logger  │
        │+Parser│ │+4工具 ││+Store │ │+Compres│ │+日志   │
        └──┬──┘  └──┬───┘ └──┬────┘ └──┬────┘ └───┬────┘
           ▼        ▼        ▼         ▼          ▼
        远端LLM   工具实现  sessions/  近窗+摘要   logs/agent.log
        /mock

   共享数据模型（所有模块共用，无反向依赖）：domain
   （Role/MessageType/Message/ToolCall/ToolResult/TraceRecord/Session/AgentConfig）
```

**依赖方向**：`cli → runtime → {llm, tool, session, context, trace}`；反向依赖被禁止。

---

## 3. 环境要求与快速开始

### 3.1 环境要求

| 项 | 版本 |
|---|---|
| JDK | 17 |
| Maven | 3.8+ |
| IDEA | 2022.3 或更新 |

### 3.2 用 IDEA 打开工程

1. `File → Open`，选中 `pom.xml` → `Open as Project`；
2. Maven 面板 `Reload All Maven Projects`；
3. `File → Project Structure → Project`，SDK 选 17，Language level 选 17；
4. 期望：`src/main/java`、`src/test/java` 变蓝，依赖里有 jackson/slf4j/logback/junit，**零红标**。

### 3.3 关键 `pom.xml` 片段

```xml
<properties>
  <maven.compiler.release>17</maven.compiler.release>
  <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
</properties>

<dependencies>
  <dependency>
    <groupId>com.fasterxml.jackson.core</groupId>
    <artifactId>jackson-databind</artifactId>
    <version>2.17.2</version>
  </dependency>
  <dependency>
    <groupId>org.slf4j</groupId>
    <artifactId>slf4j-api</artifactId>
    <version>2.0.13</version>
  </dependency>
  <dependency>
    <groupId>ch.qos.logback</groupId>
    <artifactId>logback-classic</artifactId>
    <version>1.5.6</version>
  </dependency>
  <dependency>
    <groupId>org.junit.jupiter</groupId>
    <artifactId>junit-jupiter</artifactId>
    <version>5.10.2</version>
    <scope>test</scope>
  </dependency>
</dependencies>

<build>
  <plugins>
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-surefire-plugin</artifactId>
      <version>3.2.5</version>
    </plugin>
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-shade-plugin</artifactId>
      <version>3.5.3</version>
      <executions>
        <execution>
          <phase>package</phase>
          <goals><goal>shade</goal></goals>
          <configuration>
            <transformers>
              <transformer implementation="org.apache.maven.plugins.shade.resource.ManifestResourceTransformer">
                <mainClass>com.example.miniagent.cli.Main</mainClass>
              </transformer>
            </transformers>
          </configuration>
        </execution>
      </executions>
    </plugin>
  </plugins>
</build>
```

### 3.4 四条入口

```bash
# 1) 跑全部测试
mvn clean test

# 2) 打可执行 jar
mvn clean package

# 3) 控制台模式
java -jar target/mini-agent-1.0.0.jar

# 4) 简易前端（推荐用于演示）
#    IDEA 里 Run：src/main/java/com/example/miniagent/cli/WebMain.java
#    浏览器打开 http://localhost:8080（换端口：Program arguments 填 8081）
```

### 3.5 mock 模式说明

- **判定规则**：`agent.properties` 的 `apiKey` 为空（或命令行带 `--mock`）时，`AppFactory` 装配
  `llm/MockLlmClient`，全程不发起网络请求。
- **用途**：无网络/无 key 环境下演示循环与工具链路。
- ★ **重要行为**：`MockLlmClient` **按顺序返回预置脚本**，**不解析输入、不做意图识别**。
  因此 mock 下会出现「问算术回待办」这类**答非所问**，这不是缺陷，而是脚本被逐条消费
  （脚本耗尽后重复最后一条）。
- **两条使用约定**：
    1. **不要用 mock 模式的回答内容判断会话隔离或追问效果**——回答与输入无关；
       这类结论以 `AppFactoryTest` / `EndToEndScenarioTest` 为准；
    2. 若演示要「问什么答什么」，请填真实 `apiKey`（走 `OpenAiLlmClient`），
       或启用 `cli/DemoLlmClient`（关键词路由演示 LLM，由 `WebMain` 反射注入）。

---

## 4. 配置说明（`src/main/resources/agent.properties`）

```properties
baseUrl=https://api.openai.com/v1
apiKey=
model=gpt-4o-mini
maxLoopTurns=6
maxContextTurns=10
maxContextChars=8000
retryCount=2
timeoutSeconds=30
```

| 字段 | 含义 | 默认值 | 非法/缺失时行为 |
|---|---|---|---|
| `baseUrl` | LLM 接口基址（OpenAI 兼容，带 `/v1`） | `https://api.openai.com/v1` | 用默认值 + `WARN` |
| `apiKey` | 鉴权 key；**留空即 mock 模式** | 空 | 空值合法 |
| `model` | 模型名，写进请求体 | `gpt-4o-mini` | 用默认值 |
| `maxLoopTurns` | **单次 `run()`** 内最大「LLM 决策 + 工具执行」轮数 | `6` | 非数字或 ≤0 → 回退默认 |
| `maxContextTurns` | 送入 LLM 的最大历史轮数（近窗） | `10` | 同上 |
| `maxContextChars` | context 字符上限，超出触发**基础压缩** | `8000` | 同上 |
| `retryCount` | LLM 调用失败的重试次数（不含首次） | `2` | 同上 |
| `timeoutSeconds` | 单次 LLM 请求超时秒数 | `30` | 同上 |

> 承载类 `domain/AgentConfig`；读取与校验在 `cli/AppFactory`。改配置后**必须重跑 `mvn clean package`**。

---

## 5. 工具清单表

注册表 `tool/ToolRegistry` 当前注册 **4 个工具**。每个工具都实现 `tool/Tool`：
`name()` / `description()` / `parametersSchema()` / `execute(Map<String,Object>) → ToolResult`。

| 工具名 | 描述 | 参数 Schema | 示例调用 |
|---|---|---|---|
| `calculator` | 四则运算表达式计算 | `{"type":"object","properties":{"expression":{"type":"string"}},"required":["expression"]}` | `{"expression":"(12+8)*3/5"}` |
| `search` | 检索资料（**mock**） | `{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}` | `{"query":"Java 17 新特性"}` |
| `weather` | 查询城市天气（**mock 数据源**） | `{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}` | `{"city":"上海"}` |
| `todo` | 会话内待办增/查 | `{"type":"object","properties":{"op":{"type":"string"},"item":{"type":"string"}},"required":["op"]}` | `{"op":"add","item":"写周报"}` |

**Schema 如何驱动决策**：`llm/OpenAiLlmClient` 把全部工具的 `name + description + parametersSchema`
注入 system 消息，并写明输出协议；模型据此选 `tool_call.name` 与 `arguments`。
Runtime 只按名字查表、执行、回填，**不做关键字硬匹配**（`SimpleRouter` 仅在无法解析协议对象时兜底）。

> 参数名以各类 `parametersSchema()` 的实际返回为准（`ToolRegistryTest` 内有断言）。

---

## 6. 循环流程说明

```
run(sessionId, input)
 ① 装配：SessionManager.get(sessionId) → ContextManager.build(session, input) → messages
 ② 问 LLM：llmClient.chat(messages) → OutputParser.parse(raw) → { thought, tool_call, final_answer }
 ③ 决策：final_answer != null → 立即返回        ← 终止条件 A
        tool_call != null    → registry.find(name) → execute(args) → 工具结果回填
 ④ 回填后回到 ①，进入下一轮                     ← 循环条件
```

| 终止原因 | 触发点 | 返回内容 | trace |
|---|---|---|---|
| **A 正常终止** | 任一决策轮 `final_answer != null` | 该原文 | `status=OK` |
| **B 轮次超限** | 累计轮数达 `maxLoopTurns` | 兜底文案 | `status=MAX_TURNS` |
| **C LLM 失败** | 重试 `retryCount` 次后仍抛 `LlmException` | 兜底文案 | `status=ERROR` |

★ **排错必读**：`run()` 一拿到 `final_answer` 就立刻返回，因此
**一次 `run()` 消耗的脚本/请求条数 = 本次工具调用次数 + 1**；
多写的 `final_answer` 会被**下一次 `run()` 吃掉**，造成脚本错位。

---

## 7. Session 与 Context 说明

### 7.1 Session

- 结构（`domain/Session`）：`sessionId` / `userId` / `messages` / `contextSummary` / `turnCount` / `createdAt`。
- 门面（`session/SessionManager`）：`get(sessionId)`、`save(session)`、`getOrCreate(sessionId, userId)`、
  `createSession(userId)`、`listByUser(userId)`、`appendMessage(sessionId, message)`。
- 隔离机制：以 `sessionId` 为键，一会话一份 `messages`。CLI 的 `:new <userId>` **自造新 sessionId**
  （`s-` + UUID 前 8 位），因此同一 `userId` 连开两次得到**两个不同会话**。
- 接续：`session/FileSessionStore` 把会话 JSON 落盘到 `sessions/`，进程重启后仍可列举与切回。
- 双窗口：`:new A` 两次 → 两个 sessionId，各自只见自己的消息（**消息级隔离已通过测试**）。

### 7.2 Context：哪些信息入 context，为什么

| # | 放入内容 | 理由 |
|---|---|---|
| 1 | system 提示（协议 + 全部工具 name/description/schema） | 让 LLM 能**基于 Schema 自主决策** |
| 2 | 最近 `maxContextTurns` 轮 user/assistant 消息 | 支持**纯对话追问** |
| 3 | 本轮 user 输入 | 必须入 |
| 4 | 本轮的 `tool_call` / `tool_result` 消息对 | 支持**带工具追问**（"那明天呢？"需看到刚查过的天气） |
| 5 | `contextSummary` | 被裁掉的早期轮次以摘要保留要点，**记住之前状态** |

**不入 context 的**：trace 记录、完整历史原始消息（只保留「摘要 + 近窗」）、日志文本。

**压缩策略（基础实现）**：轮数超 `maxContextTurns` 或字符数超 `maxContextChars` 时，
`context/ContextCompressor` 把被裁早期轮次压成 `contextSummary` 写回 `Session`，
并调用 `TraceLogger.logContextCompress(...)` 留痕；**不做** LLM 二次摘要等复杂压缩。

---

## 8. 异常处理清单（六类）

| # | 异常 | 场景 | 应对 | 用户可见结果 |
|---|---|---|---|---|
| 1 | `llm/LlmException` | 网络不可达、401/429、读超时 | 按 `retryCount` 重试，仍失败则**终止本轮** | 兜底文案 + `status=ERROR` |
| 2 | LLM 输出**不符合协议** | 非 JSON / 字段残缺 | 先尝试提取协议对象；失败则整段当 `final_answer` 返回 | 降级为直接回答，不崩 |
| 3 | **工具名不存在** | 幻觉出未注册工具 | `find()` 返回空 → 生成 `tool_result("unknown tool: x")` **回填给 LLM** | 模型自行纠正 |
| 4 | `tool/ToolException` | 表达式非法、缺 `city` | 捕获后转成**错误文本回填**，不抛到 CLI | 模型改参数重试 |
| 5 | **配置缺失/非法** | 缺字段、数值越界 | 启动期校验 + 默认值兜底 + `WARN` | 仍可启动 |
| 6 | **会话持久化 IO 异常** | 目录不可写、JSON 损坏 | 捕获并记 `ERROR`，**降级为内存态** | 会话仍可用 |

> 达到 `maxLoopTurns` 属**正常终止**（条件 B），不抛异常。

---

## 9. Trace / 日志说明

| 类型 | 载体 | 内容 |
|---|---|---|
| 内存 trace | `trace/TraceLogger` | `TraceRecord`：`sessionId` / `turn` / `toolName` / `status` / `latencyMs` |
| 文本日志 | logback → **`logs/agent.log`** | 运行期 INFO/WARN/ERROR，含工具调用与错误 |

`TraceLogger` 对外方法：`logTrace`、`logTurn`、`logContextCompress`、`bySession`、`all`、
`allTurns`、`turnsBySession`、`countByStatus`、`exportToJson`。

**日志示例行**：

```
2026-12-15 16:30:12,345 INFO  c.e.m.trace.TraceLogger - trace session=s-1a2b3c4d turn=1 tool=weather status=OK latencyMs=42
2026-12-15 16:31:02,101 WARN  c.e.m.runtime.AgentRuntime - maxLoopTurns=6 reached, fallback to default answer
```

**如何查看**：

```powershell
Get-Content .\logs\agent.log -Tail 30 -Wait
Select-String -Path .\logs\agent.log -Pattern "tool=weather|tool=todo|status=ERROR"
```

---

## 10. 测试说明

### 10.1 命令

```bash
mvn clean test                                       # 全量
mvn test -Dtest=CalculatorToolTest                   # 单类
mvn test -Dtest=ToolRegistryTest#registry_exposes_schema   # 单方法
```

报告位置：`target/surefire-reports/`。

### 10.2 用例清单（TC1–TC8）

| 编号 | 测试类 | 覆盖点 |
|---|---|---|
| TC1 | `ToolRegistryTest` | 注册、按名查找、三要素非空、未知工具返回空 |
| TC2 | `CalculatorToolTest` | 四则/括号、非法表达式抛 `ToolException` |
| TC3 | `SearchWeatherToolTest` | search / weather 的 mock 行为、缺参数报错 |
| TC4 | `OutputParserTest` | 三要素提取、`tool_call=null`、非 JSON 降级 |
| TC5 | `SessionIsolationTest` | 会话增删改查、同 userId 多会话互不干扰、落盘回读 |
| TC6 | `ContextCompressorTest` | 轮次裁剪、字符超限摘要、摘要进 context |
| TC7 | `RuntimeLoopTest` | 循环四步、终止 A/B/C、多工具链、trace |
| TC8 | `EndToEndScenarioTest` | 双窗口独立 + 接续 + 追问 + 待办隔离 |
| 补充 | `AppFactoryTest` | 装配、`:new` 生成新会话 |
| 支撑 | `testsupport/TestAccess` | 反射访问包内私有成员 |

### 10.3 当前状态（基线）

```
Tests run: 78, Failures: 0, Errors: 0, Skipped: 1
BUILD SUCCESS
```

`Skipped: 1` = `EndToEndScenarioTest.todo_data_is_isolated_when_wrapped`，
因**已知限制 #9** 被 `@Disabled` 挂起。

### 10.4 手工验收（Web 端）

Run `cli/WebMain.java` → 浏览器 `http://localhost:8080`。
**判读提醒**：mock 模式下**不要**用回答内容判断隔离与追问——只把「工具是否被调用」
（日志 `tool=` 行、`sessions/` 落盘）和「待办清单内容」当作前端证据；其余结论以测试为准。

---

## 11. 已知限制

| # | 限制 | 影响 | 性质 |
|---|---|---|---|
| 1 | `search` 为 mock，不联网 | 检索答案不真实 | 题目允许 |
| 2 | `weather` 为 mock 数据源 | 天气固定 | 题目允许 |
| 3 | context 压缩为基础实现 | 超长会话语义保真度有限 | 题目明确不实现复杂压缩 |
| 4 | **`TodoTool` 待办数据未按会话隔离** | 会话 A 能读到 B 的待办 | **缺陷 #9**（对应用例 `@Disabled`） |
| 5 | **`ToolRegistries.defaultRegistry()` 复用工具实例** | 多次取注册表时状态互污染 | **缺陷 #10** |
| 6 | 无并发写保护、无鉴权 | 仅适用于单进程演示 | MVP 范围 |
| 7 | trace 只到工具级 | 无 token 用量分析 | MVP 范围 |
| 8 | 未实现 `read_docs` / `time` 工具 | 无文档读取 | 题目允许自选，**不构成缺项** |
| 9 | 前端 v1 的 `/api/trace` 返回空列表 | 浏览器看不到 trace | v2 接 `bySession` |
| 10 | **mock 模式为顺序应答** | mock 下回答与输入无关 | 设计行为，见 §3.5 |

---

## 12. 项目结构与类清单

```
mini-agent/
├── pom.xml
├── README.md
├── .gitignore
├── sessions/                      # 会话落盘（运行后生成，不入库）
├── logs/                          # agent.log（运行后生成，不入库）
└── src/
    ├── main/
    │   ├── java/com/example/miniagent/
    │   │   ├── domain/            # 数据模型（无依赖）
    │   │   ├── tool/              # 工具与注册表
    │   │   ├── llm/               # LLM 客户端与输出解析
    │   │   ├── session/           # 会话与存储
    │   │   ├── context/           # 上下文装配与压缩
    │   │   ├── runtime/           # ★核心循环
    │   │   ├── trace/             # 链路记录
    │   │   └── cli/               # 入口与装配（含 Web 演示）
    │   └── resources/
    │       ├── agent.properties
    │       ├── logback.xml
    │       └── web/index.html     # 简易前端单页（原生 JS，无 CDN）
    └── test/java/com/example/miniagent/
        ├── testsupport/TestAccess.java
        └── （TC1~TC8 + AppFactoryTest）
```

| 包 | 类 | 职责 |
|---|---|---|
| domain | Role / MessageType / Message / ToolCall / ToolResult / TraceRecord / Session / AgentConfig | 共享数据模型 |
| tool | Tool / ToolSpec / ToolException / ToolRegistry / CalculatorTool / SearchTool / WeatherTool / TodoTool / ToolRegistries | 工具与注册表 |
| llm | ChatMessage / LlmClient / LlmException / LlmResponse / OutputParser / OpenAiLlmClient / MockLlmClient | 模型调用与协议解析 |
| session | SessionStore / InMemorySessionStore / FileSessionStore / SessionManager | 会话与落盘 |
| context | ContextManager / ContextCompressor | 上下文装配与压缩 |
| runtime | AgentRuntime / SimpleRouter | ★四步循环与决策 |
| trace | TraceLogger | trace 记录与查询 |
| cli | Main / AppFactory / SessionScopedTodoTool / **WebMain / WebServer / WebChatService / DemoLlmClient** | 入口、装配与 Web 演示 |

---

## 13. LLM 输出协议

```json
{"thought":"先算一下","tool_call":{"name":"calculator","arguments":{"expression":"(12+8)*3/5"}},"final_answer":null}
```

- 需要工具：`tool_call` 非 null，`final_answer` 为 null；
- 直接回答：`tool_call` 为 null，`final_answer` 为回答文本。

---

## 14. 简易前端（Web 演示）

> 定位：**演示与手工验收的辅助入口**，不替代测试。

### 14.1 启动

1. IDEA 里 `Run` → `cli/WebMain.java`；2. 控制台出现 `[web] 已启动，浏览器打开： http://localhost:8080`；
3. 浏览器打开该地址（**必须 http，`file://` 访问不到 `/api/*`**）。

### 14.2 界面

- 左右两面板绑定固定 session：`s-web-1` / `s-web-2`，**天然就是双窗口场景**，无需 `:new`/`:switch`；
- 顶部 chip 展示已注册工具，**悬停即显示完整参数 Schema JSON**——「注册表含 Schema」最直观的证据；
- 每个面板带快捷按钮（查天气 / 记个待办 / 算一下 / 追问 / 写周报）。

### 14.3 验证对照

| 操作 | 期望 | 对应验收点 | 前提 |
|---|---|---|---|
| 悬停 chip | 显示参数 Schema JSON | 注册表含 Schema | 任意模式 |
| 窗口1「查天气」 | 日志出现 `tool=weather` | 循环四步 | 任意模式 |
| 窗口1 记待办后追问待办 | 回本会话清单（不含窗口2 条目） | **缺陷 #9 复现** | 任意模式（工具真实输出） |
| 窗口2「写周报」 | 不调工具，直接回大纲 | 直接回复分支 | **需真实模型或 DemoLlmClient** |
| 两面板互查 | 各自只见自己消息 | 消息级会话隔离 | **需真实模型或 DemoLlmClient**；mock 下不可判 |

### 14.4 接口一览

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/` | 返回 `resources/web/index.html` |
| POST | `/api/chat` | 入参 `{"sessionId","input"}`；返回 `{"sessionId","reply","latencyMs"}` |
| GET | `/api/tools` | 返回 `{"tools":[{"name","description","schema"}]}` |
| GET | `/api/trace` | v1 返回空列表 |

### 14.5 让前端「问什么答什么」（可选，二选一）

| 方案 | 操作 |
|---|---|
| 换真实模型 | `agent.properties` 填 `apiKey` / `baseUrl`，重跑 |
| 演示 LLM | 启用 `cli/DemoLlmClient`（`WebMain` 反射注入 `AgentRuntime` 的 `LlmClient` 字段） |

> `DemoLlmClient` 依赖 `WebServer` 默认的**串行**请求处理（`setExecutor(null)`）保证状态安全；
> 若改为多线程 executor，需按 session 隔离其状态。