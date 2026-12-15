package com.example.miniagent.context;

import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Role;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;
import com.example.miniagent.llm.ChatMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 临时演示程序：构造 20 条消息（4 轮 × 5 条），打印压缩前 / 压缩后 的消息条数、摘要与组装结果。
 * 运行：IDEA 里右键 → Run 'ContextDemo.main()'。
 *
 * <p>Message 是 private 字段 + getter/setter，这里用 setter 构造（若你有静态工厂，也可换成工厂）。
 */
public class ContextDemo {

    public static void main(String[] args) {
        AgentConfig config = new AgentConfig();
        config.setMaxLoopTurns(8);
        config.setMaxContextTurns(4);                 // 保留窗口 = 4 × 2 = 8 条
        config.setMaxContextChars(600);

        Session session = new Session();
        session.setSessionId("demo-context");
        session.setUserId("demo-user");
        session.setMessages(new ArrayList<>());

        for (int turn = 1; turn <= 4; turn++) {       // 4 轮 × 5 条 = 20 条
            int input = turn * 10;
            session.getMessages().add(userInput("第" + turn + "轮：把 " + input + " 翻一倍"));
            session.getMessages().add(thought("需要调用 calculator 计算 " + input + "*2"));
            session.getMessages().add(toolCall("calculator", Map.of("expr", input + "*2")));
            session.getMessages().add(toolResult(String.valueOf(input * 2)));
            session.getMessages().add(finalAnswer("结果是 " + input * 2));
        }

        ContextManager manager = new ContextManager(config);

        System.out.println("=== 压缩前 ===");
        System.out.println("session.messages = " + session.getMessages().size() + " 条");
        System.out.println("messages 总字符数 = " + sessionChars(session));
        System.out.println("contextSummary = "
                + (isBlank(session.getContextSummary()) ? "(空)" : session.getContextSummary()));

        List<ChatMessage> chat = manager.build(session,
                "你是一个最小可用的助手，需要计算时调用 calculator 工具。");

        System.out.println();
        System.out.println("=== 压缩后（刚跑完 ContextManager.build）===");
        System.out.println("session.messages = " + session.getMessages().size() + " 条");
        System.out.println("contextSummary = " + session.getContextSummary());
        System.out.println("组装后的 ChatMessage = " + chat.size() + " 条：");
        for (int i = 0; i < chat.size(); i++) {
            ChatMessage cm = chat.get(i);
            System.out.printf("  [%d] %-10s | %s%n", i, cm.getRole(), preview(cm.getContent()));
        }
        System.out.println();
        System.out.println("上下文总字符数 = " + chatChars(chat)
                + "（maxContextChars 限额 " + config.getMaxContextChars() + "）");
        System.out.println("提示：再次运行本 main，20 条消息会重新构造，结果一致（本步不做落盘）。");
    }

    // ================================================================ 构造辅助

    private static Message base(Role role, MessageType type, String content) {
        Message m = new Message();
        m.setRole(role);
        m.setType(type);
        m.setContent(content);
        return m;
    }

    private static Message userInput(String content) {
        return base(Role.USER, MessageType.USER_INPUT, content);
    }

    private static Message thought(String content) {
        return base(Role.ASSISTANT, MessageType.THOUGHT, content);
    }

    private static Message finalAnswer(String content) {
        return base(Role.ASSISTANT, MessageType.FINAL_ANSWER, content);
    }

    private static Message toolResult(String content) {
        return base(Role.TOOL, MessageType.TOOL_RESULT, content);
    }

    private static Message toolCall(String name, Map<String, Object> args) {
        Message m = base(Role.ASSISTANT, MessageType.TOOL_CALL, "");
        ToolCall call = new ToolCall();
        call.setName(name);
        call.setArguments(args);
        m.setToolCall(call);
        return m;
    }

    // ================================================================ 打印辅助

    private static int sessionChars(Session session) {
        int total = 0;
        for (Message m : session.getMessages()) {
            if (m.getContent() != null) {
                total += m.getContent().length();
            }
        }
        return total;
    }

    private static int chatChars(List<ChatMessage> chat) {
        int total = 0;
        for (ChatMessage cm : chat) {
            if (cm.getContent() != null) {
                total += cm.getContent().length();
            }
        }
        return total;
    }

    private static String preview(String content) {
        if (content == null) {
            return "";
        }
        return content.length() <= 60 ? content : content.substring(0, 60) + "…";
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}