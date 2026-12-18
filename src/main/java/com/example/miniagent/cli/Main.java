package com.example.miniagent.cli;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.TraceRecord;

import java.io.InputStream;
import java.io.PrintStream;
import java.util.List;
import java.util.Scanner;


/**
 * 命令行入口：读一行 -> 判断是指令还是对话 -> 交给 AgentRuntime。
 * 任何异常都在循环内兜住，绝不退出进程。
 */
public final class Main {

    private static final int LIST_PREVIEW = 30;
    private static final int HISTORY_PREVIEW = 60;
    private static final int RECENT_MESSAGES = 5;
    private static final int RECENT_TRACES = 10;
    private static final String LINE = "------------------------------------------------------------";

    private final AppFactory.App app;
    private final PrintStream out;
    private final Scanner scanner;

    private String currentUserId = AppFactory.DEFAULT_USER_ID;
    private Session currentSession;

    public Main(AppFactory.App app, InputStream in) {
        this(app, in, System.out);
    }

    public Main(AppFactory.App app, InputStream in, PrintStream out) {
        this.app = app;
        this.out = out;
        this.scanner = new Scanner(in);
    }

    public static void main(String[] args) {
        new Main(AppFactory.buildApp(), System.in).run();
    }

    /**
     * ★ Session 的 id 统一出口。全文件只有这里调用 Session 的 id getter，
     *   所以万一方法名不对，只改这一行。
     */
    private static String idOf(Session session) {
        return session.getSessionId();   // ← 若本机方法名不是 getSessionId()，只改这一处
    }

    /** 主循环。 */
    public void run() {
        currentSession = app.openDefaultSession(currentUserId);

        out.println("输入内容回车即可对话；输入 :help 查看指令");
        out.println("[启动] 当前用户 = " + currentUserId + "，当前会话 = " + idOf(currentSession));

        while (true) {
            out.print("\n[" + idOf(currentSession) + "] > ");
            out.flush();

            String line;
            try {
                if (!scanner.hasNextLine()) {
                    out.println();
                    out.println("再见");
                    return;
                }
                line = scanner.nextLine();
            } catch (RuntimeException e) {
                out.println("[输入读取失败] " + e.getMessage() + "，已忽略本次输入");
                continue;
            }

            String input = line == null ? "" : line.trim();
            if (input.isEmpty()) {
                continue;
            }
            if (input.startsWith(":")) {
                if (!handleCommand(input)) {
                    return;
                }
            } else {
                handleChat(input);
            }
        }
    }

    /** 指令分发。返回 false 表示退出。 */
    private boolean handleCommand(String input) {
        String[] parts = input.split("\\s+", 2);
        String cmd = parts[0].toLowerCase();
        String arg = parts.length > 1 ? parts[1].trim() : "";

        try {
            switch (cmd) {
                case ":help":
                    printHelp();
                    return true;
                case ":new":
                    if (arg.isEmpty()) {
                        out.println("[提示] 用法：:new <userId>");
                        return true;
                    }
                    currentUserId = arg;
                    currentSession = app.newSession(arg);
                    out.println("[新会话] userId=" + arg + " sessionId=" + idOf(currentSession) + "（已自动切换）");
                    return true;
                case ":switch":
                    if (arg.isEmpty()) {
                        out.println("[提示] 用法：:switch <sessionId>");
                        return true;
                    }
                    Session target = app.sessions().get(arg);
                    if (target == null) {
                        out.println("[提示] 未找到会话 " + arg + "，可用 :list 查看当前用户的会话");
                        return true;
                    }
                    currentSession = target;
                    currentUserId = target.getUserId();
                    out.println("[已切换] sessionId=" + idOf(target));
                    printRecent(target, RECENT_MESSAGES);
                    return true;
                case ":list":
                    printSessionList();
                    return true;
                case ":history":
                    printHistory(currentSession);
                    return true;
                case ":trace":
                    printTraces(currentSession);
                    return true;
                case ":exit":
                case ":quit":
                    out.println("再见");
                    return false;
                default:
                    out.println("[提示] 未知指令 " + cmd + "，输入 :help 查看全部指令");
                    return true;
            }
        } catch (RuntimeException e) {
            out.println("[指令执行出错] " + cmd + " -> " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return true;
        }
    }

    /** 普通对话：交给 runtime，并打印分隔线 + 返回文本。 */
    private void handleChat(String input) {
        String sessionId = idOf(currentSession);
        // 关键：把当前 sessionId 绑到执行线程上，供 SessionScopedTodoTool 实现按会话隔离
        SessionScopedTodoTool.setCurrentSessionId(sessionId);
        try {
            String answer = app.runtime().run(sessionId, input);
            out.println(LINE);
            out.println(answer == null ? "(空回复)" : answer);
        } catch (RuntimeException e) {
            // runtime 约定不抛异常，这里是最后一道兜底：打印友好提示并继续循环
            out.println(LINE);
            out.println("[执行异常，已兜底] " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            SessionScopedTodoTool.clearCurrentSession();
        }
    }

    private void printHelp() {
        out.println("可用指令：");
        out.println("  :help                打印本说明");
        out.println("  :new <userId>        新建会话（模拟开新窗口），打印新 sessionId 并自动切换");
        out.println("  :switch <sessionId>  切换到指定会话，并打印该会话最近 " + RECENT_MESSAGES + " 条消息摘要");
        out.println("  :list                列出当前用户所有会话（sessionId、消息数、最近一条内容前 " + LIST_PREVIEW + " 字）");
        out.println("  :history             打印当前会话全部消息（类型 + 内容前 " + HISTORY_PREVIEW + " 字）");
        out.println("  :trace               打印当前会话最近的工具调用记录（工具名、状态、耗时）");
        out.println("  :exit / :quit        退出");
        out.println("其它输入一律当作对话内容发给 Agent。");
    }

    private void printSessionList() {
        List<Session> all = app.sessions().listByUser(currentUserId);
        if (all == null || all.isEmpty()) {
            out.println("[会话列表] 用户 " + currentUserId + " 暂无会话");
            return;
        }
        out.println("[会话列表] 用户 " + currentUserId + "，共 " + all.size() + " 个会话：");
        for (Session s : all) {
            List<Message> messages = s.getMessages();
            int count = messages == null ? 0 : messages.size();
            String last = count == 0 ? "(空)" : preview(lastContent(s), LIST_PREVIEW);
            String mark = idOf(s).equals(idOf(currentSession)) ? "   <- 当前会话" : "";
            out.println("  - " + idOf(s) + " | 消息数=" + count + " | 最近：" + last + mark);
        }
    }

    private void printHistory(Session session) {
        List<Message> messages = session.getMessages();
        if (messages == null || messages.isEmpty()) {
            out.println("[历史] 会话 " + idOf(session) + " 暂无消息");
            return;
        }
        out.println("[历史] 会话 " + idOf(session) + "，共 " + messages.size() + " 条：");
        int no = 1;
        for (Message m : messages) {
            out.println("  " + (no++) + ". [" + m.getType() + "] " + preview(m.getContent(), HISTORY_PREVIEW));
        }
    }

    private void printRecent(Session session, int limit) {
        List<Message> messages = session.getMessages();
        if (messages == null || messages.isEmpty()) {
            out.println("[摘要] 该会话暂无消息");
            return;
        }
        int from = Math.max(0, messages.size() - limit);
        out.println("[摘要] 最近 " + (messages.size() - from) + " 条：");
        for (int i = from; i < messages.size(); i++) {
            Message m = messages.get(i);
            out.println("  " + (i + 1) + ". [" + m.getType() + "] " + preview(m.getContent(), HISTORY_PREVIEW));
        }
    }

    private void printTraces(Session session) {
        List<TraceRecord> records = app.traceLogger().bySession(idOf(session));
        if (records == null || records.isEmpty()) {
            out.println("[Trace] 会话 " + idOf(session) + " 暂无工具调用记录");
            return;
        }
        int from = Math.max(0, records.size() - RECENT_TRACES);
        out.println("[Trace] 会话 " + idOf(session) + "，共 " + records.size()
                + " 条（显示最近 " + (records.size() - from) + " 条）：");
        for (int i = from; i < records.size(); i++) {
            TraceRecord r = records.get(i);
            // ★ 修正：getTool() -> getToolName()
            out.println("  - tool=" + r.getToolName() + " status=" + r.getStatus()
                    + " latency=" + r.getLatencyMs() + "ms");
        }
    }

    private static String lastContent(Session session) {
        List<Message> messages = session.getMessages();
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        return messages.get(messages.size() - 1).getContent();
    }

    private static String preview(String text, int max) {
        if (text == null) {
            return "(null)";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "...";
    }
}