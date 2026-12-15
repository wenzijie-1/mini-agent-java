package com.example.miniagent.context;

import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 基础上下文压缩器（不实现向量检索 / 分层记忆等复杂压缩）。
 *
 * <p>触发条件（任一成立即压缩）：
 * <ol>
 *   <li>session.messages 条数 &gt; maxContextTurns × 2</li>
 *   <li>session.messages 总字符数 &gt; maxContextChars</li>
 * </ol>
 *
 * <p>动作：把保留窗口之外的最旧消息"折叠"为一句摘要文本，合并进 session.contextSummary，
 * 再从 session.messages 中删除这些旧消息（保留最近 maxContextTurns × 2 条）。
 *
 * <p>硬约束（本步验收点）：TOOL_CALL 与紧随其后的 TOOL_RESULT 是**一个不可分割单元**，
 * 要么都折叠、要么都保留。否则模型会看到"孤立的工具结果"，
 * "刚才那个结果再算一遍"这类带工具追问就会失效。
 *
 * <p>注意：domain.Session 是 private 字段 + getter/setter，本类一律走 getter/setter。
 */
public class ContextCompressor {

    private static final Logger log = LoggerFactory.getLogger(ContextCompressor.class);

    /** 长期摘要最多保留的字符数（超出时从头部截断，保留最近的部分）。 */
    private static final int SUMMARY_KEEP_CHARS = 500;

    /** 折叠摘要里每条内容最多取多少个字。 */
    private static final int SNIPPET_CHARS = 50;

    private final AgentConfig config;

    public ContextCompressor(AgentConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    /**
     * 需要时压缩会话：折叠旧消息 → 合并摘要 → 从 messages 中移除。
     * 未触发条件时不做任何修改。
     */
    public void compressIfNeeded(Session session) {
        if (session == null) {
            return;
        }
        List<Message> messages = session.getMessages();
        if (messages == null || messages.isEmpty()) {
            return;                                                     // 空会话没什么可压
        }

        int size = messages.size();
        int window = Math.max(1, config.getMaxContextTurns()) * 2;       // 保留窗口（条数）
        int maxChars = config.getMaxContextChars();

        boolean tooMany = size > window;
        boolean tooLong = maxChars > 0 && totalChars(messages) > maxChars;
        if (!tooMany && !tooLong) {
            return;                                                     // ① 未触发：原样返回
        }

        // ② 条数维度：把窗口之外的旧消息全部折叠
        int cut = Math.max(0, size - window);

        // ③ 字符维度：继续向前推进切点，直到剩余内容回到限额内（至少保留最新 1 条）
        while (cut < size - 1 && maxChars > 0 && totalChars(messages.subList(cut, size)) > maxChars) {
            cut++;
        }

        // ④ 成对约束：切点正好落在 TOOL_RESULT 上，说明它的 TOOL_CALL 已被折叠
        //    —— 把结果一起折叠，绝不留下孤立结果
        while (cut < size && messages.get(cut).getType() == MessageType.TOOL_RESULT) {
            cut++;
        }

        if (cut <= 0) {
            return;                                                     // ⑤ 没有可折叠的内容
        }

        // ⑥ 生成摘要并合并进 session.contextSummary（旧摘要在前，新折叠内容在后）
        String folded = buildSummaryText(messages.subList(0, cut));
        String merged = mergeSummary(session.getContextSummary(), folded);
        session.setContextSummary(merged);

        // ⑦ 从 messages 中移除已折叠的旧消息（保留最近的部分）
        session.setMessages(new ArrayList<>(messages.subList(cut, size)));

        // ⑧ 全过程留痕，便于排查"为什么上下文变短了"
        log.debug("context compressed, removed {} messages, summary length={}", cut, merged.length());
    }

    // ==================================================================== 折叠摘要

    /**
     * 把被折叠掉的旧消息拼成一句摘要。
     * 形如： [早期对话摘要] 用户曾询问：帮我算 30+30；Agent 曾调用 calculator 得到 60。
     */
    private String buildSummaryText(List<Message> removed) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < removed.size(); i++) {
            Message m = removed.get(i);
            if (m == null || m.getType() == null) {
                continue;                                               // 脏数据直接跳过
            }
            switch (m.getType()) {
                case USER_INPUT -> parts.add("用户曾询问：" + snippet(m.getContent()));
                case FINAL_ANSWER -> parts.add("Agent 曾回答：" + snippet(m.getContent()));
                case TOOL_CALL -> {
                    Message next = (i + 1 < removed.size()) ? removed.get(i + 1) : null;
                    if (next != null && next.getType() == MessageType.TOOL_RESULT) {
                        // 调用与结果并入一句，形如：Agent 曾调用 calculator 得到 60
                        parts.add("Agent 曾调用 " + toolName(m) + " 得到 " + snippet(next.getContent()));
                        i++;                                            // 结果已经并入，跳过它
                    } else {
                        parts.add("Agent 曾调用 " + toolName(m));
                    }
                }
                case TOOL_RESULT -> parts.add("得到：" + snippet(m.getContent()));
                case THOUGHT -> {
                    // 思考过程是内部中间态，不进长期摘要（避免摘要被推理噪声占满）
                }
            }
        }
        if (parts.isEmpty()) {
            return "[早期对话摘要] 被折叠的片段不含可摘要信息。";
        }
        StringBuilder sb = new StringBuilder("[早期对话摘要] ");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append("；");
            }
            sb.append(parts.get(i));
        }
        sb.append("。");
        return sb.toString();
    }

    /**
     * 摘要合并：旧摘要在前、新折叠内容在后；
     * 合并后总长超过 SUMMARY_KEEP_CHARS 时从头部截断（保留最近的部分）。
     */
    private static String mergeSummary(String oldSummary, String appended) {
        String merged;
        if (oldSummary == null || oldSummary.isBlank()) {
            merged = appended;
        } else {
            merged = oldSummary + appended;
        }
        if (merged.length() > SUMMARY_KEEP_CHARS) {
            merged = merged.substring(merged.length() - SUMMARY_KEEP_CHARS);
        }
        return merged;
    }

    // ==================================================================== 小工具

    /** messages 总字符数：按 Java 字符（char）计数，只统计 content。 */
    private static int totalChars(List<Message> messages) {
        int total = 0;
        for (Message m : messages) {
            if (m != null && m.getContent() != null) {
                total += m.getContent().length();
            }
        }
        return total;
    }

    private static String toolName(Message m) {
        ToolCall tc = m.getToolCall();
        if (tc == null || tc.getName() == null || tc.getName().isBlank()) {
            return "未知工具";
        }
        return tc.getName();
    }

    /** 取前 SNIPPET_CHARS 个字，多余用省略号；换行折叠成空格，避免摘要出现多行。 */
    private static String snippet(String content) {
        if (content == null) {
            return "";
        }
        String s = content.strip().replaceAll("\\s+", " ");
        if (s.length() <= SNIPPET_CHARS) {
            return s;
        }
        return s.substring(0, SNIPPET_CHARS) + "…";
    }
}