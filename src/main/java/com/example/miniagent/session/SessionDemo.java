package com.example.miniagent.session;

import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;

import java.io.File;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 临时演示程序：模拟“用户 A 开两个窗口”，并验证：
 * 1) s1 / s2 的消息列表互相独立；
 * 2) 已落盘，重新运行本 main 会在原有消息基础上继续追加（接续）。
 *
 * <p>说明：domain.Session 的字段是 private，这里全部通过 getter/setter 访问；
 * 读取 Message 的地方集中在 describe() / contains() 两个私有方法里，方便统一调整。
 */
public class SessionDemo {

    private static final String SESSION_DIR = "./sessions";
    private static final String USER_ID = "A";

    public static void main(String[] args) {
        SessionManager manager = new SessionManager(new FileSessionStore(SESSION_DIR));

        Session window1 = manager.getOrCreate("s1", USER_ID);
        Session window2 = manager.getOrCreate("s2", USER_ID);
        System.out.println("启动时：窗口1(s1) 已有 " + size(window1) + " 条消息，"
                + "窗口2(s2) 已有 " + size(window2) + " 条消息");

        // ---------- 窗口 1：查天气 + 记待办 ----------
        manager.appendMessage("s1", Message.userInput("帮我查一下北京今天的天气，然后记个待办：买牛奶"));
        manager.appendMessage("s1", Message.toolCall(newToolCall("get_weather", Map.of("city", "北京")), "trace-s1-1"));
        manager.appendMessage("s1", Message.toolResult("北京 晴，6℃", "trace-s1-1"));
        manager.appendMessage("s1", Message.toolCall(newToolCall("record_todo", Map.of("text", "买牛奶")), "trace-s1-2"));
        manager.appendMessage("s1", Message.toolResult("已记录待办：买牛奶", "trace-s1-2"));
        manager.appendMessage("s1", Message.finalAnswer("北京今天晴，6℃；已帮你记下待办：买牛奶。"));
        Session s1 = manager.get("s1");
        s1.setContextSummary("窗口1：已查询北京天气，已记录待办「买牛奶」");
        manager.save(s1);

        // ---------- 窗口 2：写周报 + 记待办 ----------
        manager.appendMessage("s2", Message.userInput("帮我写一份本周周报的提纲，并记个待办：周五交周报"));
        manager.appendMessage("s2", Message.toolCall(newToolCall("record_todo", Map.of("text", "周五交周报")), "trace-s2-1"));
        manager.appendMessage("s2", Message.toolResult("已记录待办：周五交周报", "trace-s2-1"));
        manager.appendMessage("s2", Message.finalAnswer("周报提纲：1. 本周进展 2. 遇到的问题 3. 下周计划；已记下待办：周五交周报。"));
        Session s2 = manager.get("s2");
        s2.setContextSummary("窗口2：已生成周报提纲，已记录待办「周五交周报」");
        manager.save(s2);

        print("窗口 1 / 会话 s1", manager.get("s1"));
        print("窗口 2 / 会话 s2", manager.get("s2"));

        // ---------- 隔离校验 ----------
        boolean s1HasWindow2Content = contains(manager.get("s1"), "周报");
        boolean s2HasWindow1Content = contains(manager.get("s2"), "买牛奶");
        System.out.println("隔离校验：s1 中出现窗口2 内容 = " + s1HasWindow2Content
                + "，s2 中出现窗口1 内容 = " + s2HasWindow1Content);
        if (s1HasWindow2Content || s2HasWindow1Content) {
            System.out.println("隔离校验失败：两个会话发生了串话！");
        } else {
            System.out.println("隔离校验通过：两个会话的消息列表彼此独立。");
        }

        List<Session> sessions = manager.listByUser(USER_ID);
        System.out.println("用户 " + USER_ID + " 的会话数：" + sessions.size());
        for (Session session : sessions) {
            System.out.println("  - sessionId=" + session.getSessionId()
                    + ", messages=" + size(session)
                    + ", turnCount=" + session.getTurnCount()
                    + ", summary=\"" + session.getContextSummary() + "\"");
        }

        System.out.println();
        System.out.println("提示：再次运行本 main，s1 / s2 的消息数会在现有基础上继续增长，"
                + "数据目录 = " + new File(SESSION_DIR).getAbsolutePath());
    }

    private static void print(String title, Session session) {
        System.out.println("──────────────── " + title + " ────────────────");
        System.out.println("sessionId=" + session.getSessionId()
                + ", userId=" + session.getUserId()
                + ", turnCount=" + session.getTurnCount()
                + ", createdAt=" + Instant.ofEpochMilli(session.getCreatedAt()));
        System.out.println("contextSummary=\"" + session.getContextSummary() + "\"");
        List<Message> messages = session.getMessages() == null ? List.of() : session.getMessages();
        System.out.println("messages(" + messages.size() + "):");
        for (int i = 0; i < messages.size(); i++) {
            System.out.println("    [" + i + "] " + describe(messages.get(i)));
        }
        System.out.println();
    }

    /**
     * 全 Demo 唯一读取 Message 字段的地方。
     * 当前按 private + getter 写法（getRole/getType/getContent/getToolCall）；
     * 若你的 Message 是 public 字段，只需改这一个方法里的调用。
     */
    private static String describe(Message message) {
        ToolCall call = message.getToolCall();
        String toolCallPart = (call == null) ? "" : "  toolCall=" + call.getName() + call.getArguments();
        return "role=" + message.getRole() + " type=" + message.getType()
                + " content=" + message.getContent() + toolCallPart;
    }

    private static boolean contains(Session session, String keyword) {
        List<Message> messages = session.getMessages();
        if (messages == null) {
            return false;
        }
        for (Message message : messages) {
            String content = message.getContent();
            if (content != null && content.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 全 Demo 唯一构造 ToolCall 的地方：按 no-arg 构造 + setter 写。
     */
    private static ToolCall newToolCall(String name, Map<String, Object> arguments) {
        ToolCall call = new ToolCall();
        call.setName(name);
        call.setArguments(arguments);
        return call;
    }

    private static int size(Session session) {
        List<Message> messages = session.getMessages();
        return messages == null ? 0 : messages.size();
    }
}