package com.example.miniagent.cli;

import com.example.miniagent.domain.TraceRecord;
import com.example.miniagent.runtime.AgentRuntime;
import com.example.miniagent.tool.ToolRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Web 入口（纯新增，不改任何既有签名、不改 pom.xml）。
 *
 * <p>IDEA：直接 Run 这个类，浏览器打开 http://localhost:8080
 * <p>已有 jar：java -cp target/mini-agent-1.0.0.jar com.example.miniagent.cli.WebMain 8080
 *
 * <p>设计要点：不猜任何方法名 —— 只按「字段类型」从 App 实例里取 AgentRuntime，
 * 再调用已确认的契约 AgentRuntime.run(String, String)。取不到时会把真实成员清单打印出来。
 */
public final class WebMain {

    /** 注册表里现有的工具名；以后加工具，把名字补进这个数组即可（也就不必猜枚举方法名）。 */
    private static final String[] KNOWN_TOOL_NAMES = { "calculator", "search", "weather", "todo" };

    private static final int DEFAULT_PORT = 8080;

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;

        // ★ 全文件唯一的外部依赖点：工厂方法。若这一行报错，见 SOP 第 0 步的对照表。
        //   故意用 Object 接收 —— 于是连「App 内部类叫什么名字」都不用管。
        Object app = AppFactory.buildApp();
        System.out.println("[web] App 实例 = " + app.getClass().getName());

        // 按类型取 Runtime，不猜 app.runtime() / app.getRuntime() 之类的名字。
        AgentRuntime runtime = find(AgentRuntime.class, app);
        System.out.println("[web] 已取到 " + runtime.getClass().getName());

        // 注册表可能挂在 App 上，也可能挂在 Runtime 上 —— 两处都试。
        ToolRegistry found = findOptional(ToolRegistry.class, app);
        if (found == null) {
            found = findOptional(ToolRegistry.class, runtime);
        }
        final ToolRegistry registry = found;

        WebChatService service = new WebChatService() {

            @Override
            public String chat(String sessionId, String input) {
                return runtime.run(sessionId, input);
            }

            @Override
            public List<ToolInfo> tools() {
                if (registry == null) {
                    return Collections.emptyList();
                }
                List<ToolInfo> list = new ArrayList<>();
                for (String name : KNOWN_TOOL_NAMES) {
                    registry.find(name).ifPresent(tool -> list.add(
                            new ToolInfo(tool.name(), tool.description(), tool.parametersSchema())));
                }
                return list;
            }

            @Override
            public List<TraceRecord> trace(String sessionId) {
                // v1 留空；v2 接 TraceLogger.bySession(sessionId)（该方法是已验证存在的）。
                return Collections.emptyList();
            }
        };

        WebServer server = WebServer.start(service, port);
        System.out.println("[web] 已启动，浏览器打开： http://localhost:" + port);
        System.out.println("[web] 端口被占用：Run Configuration 的 Program arguments 填 8081 再跑；停止用红色方块。");
        if (server == null) {
            throw new IllegalStateException("unreachable");
        }
    }

    // ================================================================ 反射辅助：不猜名字

    @SuppressWarnings("unchecked")
    private static <T> T find(Class<T> type, Object target) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (type.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object value = f.get(target);
                        if (value != null) {
                            return (T) value;
                        }
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException("读取字段 " + f.getName() + " 失败", e);
                    }
                }
            }
        }
        throw new IllegalStateException("在 " + target.getClass().getName() + " 里找不到类型为 "
                + type.getSimpleName() + " 的字段。实际成员如下（把这段发我即可定位）：" + inventory(target));
    }

    private static <T> T findOptional(Class<T> type, Object target) {
        try {
            return find(type, target);
        } catch (IllegalStateException e) {
            System.out.println("[web][WARN] " + e.getMessage());
            return null;
        }
    }

    /** 把目标的字段与方法签名拼成一段文本，用于失败时的自诊断。 */
    private static String inventory(Object target) {
        StringBuilder sb = new StringBuilder();
        for (Field f : target.getClass().getDeclaredFields()) {
            sb.append("\n    field  ").append(f.getType().getSimpleName()).append(' ').append(f.getName());
        }
        for (Method m : target.getClass().getMethods()) {
            if (m.getDeclaringClass() != Object.class) {
                sb.append("\n    method ").append(m.getName()).append('(');
                Class<?>[] ps = m.getParameterTypes();
                for (int i = 0; i < ps.length; i++) {
                    sb.append(i == 0 ? "" : ", ").append(ps[i].getSimpleName());
                }
                sb.append(')');
            }
        }
        return sb.toString();
    }
}