package com.example.miniagent.context;

import com.example.miniagent.domain.AgentConfig;
import com.example.miniagent.domain.Message;
import com.example.miniagent.domain.MessageType;
import com.example.miniagent.domain.Session;
import com.example.miniagent.domain.ToolCall;
import com.example.miniagent.llm.ChatMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * 上下文组装器：把 Session 里的历史消息翻译成发给 LLM 的 ChatMessage 列表。
 *
 * <p>组装顺序（固定）：
 * <ol>
 *   <li>第 0 条：ChatMessage("system", systemPrompt)</li>
 *   <li>若有长期记忆：第 1 条 ChatMessage("system", "【历史摘要】" + contextSummary)</li>
 *   <li>之后按 session.messages 的顺序逐条映射</li>
 * </ol>
 *
 * <p>映射规则与理由（见各 case 注释）：
 * <ul>
 *   <li>USER_INPUT   → ("user", content)</li>
 *   <li>THOUGHT      → ("assistant", "[思考] " + content)</li>
 *   <li>TOOL_CALL    → ("assistant", "调用工具 name 参数 argumentsJson")</li>
 *   <li>TOOL_RESULT  → ("tool", "工具返回：" + content)，超长按 maxToolResultChars 截断</li>
 *   <li>FINAL_ANSWER → ("assistant", content)</li>
 * </ul>
 *
 * <p>裁剪顺序：先让 ContextCompressor 折叠旧消息（写入长期摘要），再保证
 * a) 总条数不超过 maxContextTurns × 2（近似，system/摘要不计被删）；从最旧的"非 system"消息开始丢，
 *    但**保留最近 1 条 USER_INPUT 及其之后的所有消息**；
 * b) 总字符数不超过 maxContextChars：优先丢最旧的 Thought 与旧的工具单元，其次是旧的成对问答。
 *
 * <p>最后一道兜底：不允许出现"没有对应 TOOL_CALL 的孤立 TOOL_RESULT"。
 *
 * <p>注意：domain 类一律走 getter/setter，不直接点字段。
 */
public class ContextManager {

    private static final Logger log = LoggerFactory.getLogger(ContextManager.class);

    /** 复用同一个 ObjectMapper：写操作线程安全。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 工具结果进入上下文前的默认截断长度。 */
    private static final int DEFAULT_MAX_TOOL_RESULT_CHARS = 800;

    private static final String TRUNCATED_SUFFIX = "...(已截断)";
    private static final String THOUGHT_PREFIX = "[思考] ";
    private static final String TOOL_CALL_PREFIX = "调用工具 ";
    private static final String TOOL_RESULT_PREFIX = "工具返回：";
    private static final String SUMMARY_PREFIX = "【历史摘要】";

    private final AgentConfig config;
    private final ContextCompressor compressor;
    private final int maxToolResultChars;

    public ContextManager(AgentConfig config) {
        this(config, DEFAULT_MAX_TOOL_RESULT_CHARS);
    }

    /** 便于测试/调参的重载：单独指定工具结果截断长度（不影响规格里的单参构造）。 */
    public ContextManager(AgentConfig config, int maxToolResultChars) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.maxToolResultChars = maxToolResultChars > 0 ? maxToolResultChars : DEFAULT_MAX_TOOL_RESULT_CHARS;
        this.compressor = new ContextCompressor(config);
    }

    /**
     * 组装本轮发给 LLM 的消息列表。返回列表的第一个元素必然是 system 消息。
     */
    public List<ChatMessage> build(Session session, String systemPrompt) {
        String prompt = (systemPrompt == null) ? "" : systemPrompt;

        // ① 基础压缩：旧消息折叠进 contextSummary 并从 messages 中移除
        compressor.compressIfNeeded(session);

        // ② 先裁消息（这里还能看到 MessageType），再转成 chat 消息
        List<Message> kept = trimMessages(session.getMessages());

        // ③ 组装：system → 历史摘要 → 业务消息
        List<ChatMessage> chat = new ArrayList<>();
        chat.add(new ChatMessage("system", prompt));

        String summary = session.getContextSummary();
        if (summary != null && !summary.isBlank()) {
            chat.add(new ChatMessage("system", SUMMARY_PREFIX + summary));
        }
        for (Message m : kept) {
            chat.add(toChatMessage(m));
        }
        return chat;
    }

    /**
     * 裁剪消息列表，三条规则：
     * 1) 工具调用与其结果必须成对，凑不成对的直接丢弃，避免孤立结果；
     * 2) 条数超限时从最旧的开始丢；
     * 3) 字符超限时先丢思考过程，再丢最旧的消息，最后一条永远保留。
     */
    private List<Message> trimMessages(List<Message> messages) {
        List<Message> src = new ArrayList<>();
        if (messages != null) {
            for (Message m : messages) {
                if (m != null && m.getType() != null) {
                    src.add(m);
                }
            }
        }

        // ---- 规则 1：按「单元」切分，TOOL_CALL + 紧随的 TOOL_RESULT 合成一个单元 ----
        List<List<Message>> units = new ArrayList<>();
        for (int i = 0; i < src.size(); i++) {
            Message m = src.get(i);
            boolean isCall = (m.getType() == MessageType.TOOL_CALL);
            boolean isResult = (m.getType() == MessageType.TOOL_RESULT);

            if (isCall && i + 1 < src.size() && src.get(i + 1).getType() == MessageType.TOOL_RESULT) {
                List<Message> pair = new ArrayList<>();
                pair.add(m);
                pair.add(src.get(++i));        // 跳过下一条，它已被合并
                units.add(pair);
            } else if (isCall || isResult) {
                // 孤立调用或孤立结果：丢掉，否则模型会看到「调过工具却不知结果」而自行编造
                continue;
            } else {
                List<Message> single = new ArrayList<>();
                single.add(m);
                units.add(single);
            }
        }

        // ---- 规则 2：条数超限，从最旧的丢 ----
        int maxTurns = config.getMaxContextTurns();
        if (maxTurns > 0) {
            while (units.size() > maxTurns) {
                units.remove(0);
            }
        }

        // ---- 规则 3：字符超限，先丢思考过程，再丢最旧 ----
        int maxChars = config.getMaxContextChars();
        if (maxChars > 0) {
            // 3.1 先把最旧的思考过程逐个丢掉
            Iterator<List<Message>> it = units.iterator();
            while (it.hasNext() && charsOf(units) > maxChars) {
                List<Message> unit = it.next();
                if (unit.size() == 1 && unit.get(0).getType() == MessageType.THOUGHT) {
                    it.remove();
                }
            }
            // 3.2 还超就丢最旧的单元，但至少留一条
            while (charsOf(units) > maxChars && units.size() > 1) {
                units.remove(0);
            }
        }

        List<Message> result = new ArrayList<>();
        for (List<Message> unit : units) {
            result.addAll(unit);
        }
        return result;
    }

    /** 消息字符总数，用于判断是否超预算。 */
    private int charsOf(List<List<Message>> units) {
        int total = 0;
        for (List<Message> unit : units) {
            for (Message m : unit) {
                String content = m.getContent();
                if (content != null) {
                    total += content.length();
                }
            }
        }
        return total;
    }
    // ==================================================================== 映射

    /**
     * 单条 Message → ChatMessage 的映射规则（这里是本步的"语义核心"，逐条注释理由）。
     */
    private ChatMessage toChatMessage(Message m) {
        String content = (m.getContent() == null) ? "" : m.getContent();
        return switch (m.getType()) {
            // 用户原话：追问（"那明天呢？"）完全依赖它，必须原样保留
            case USER_INPUT -> new ChatMessage("user", content);
            // 思考过程：内部中间态，默认保留，但字符超限时是最先被丢弃的对象
            case THOUGHT -> new ChatMessage("assistant", THOUGHT_PREFIX + content);
            // 工具调用：让模型看到"自己刚才调过什么、参数是什么"，"再算一遍"才成立
            case TOOL_CALL -> new ChatMessage("assistant",
                    TOOL_CALL_PREFIX + toolName(m.getToolCall()) + " 参数 " + argumentsJson(m.getToolCall()));
            // 工具结果：模型需要它才能复算；但可能很长，先截断再进上下文
            case TOOL_RESULT -> new ChatMessage("tool", TOOL_RESULT_PREFIX + truncate(content));
            // 最终回答：历史里的回答是追问的语境，保留原文
            case FINAL_ANSWER -> new ChatMessage("assistant", content);
        };
    }

    private static String toolName(ToolCall tc) {
        if (tc == null || tc.getName() == null || tc.getName().isBlank()) {
            return "未知工具";
        }
        return tc.getName();
    }

    /** 参数序列化成 JSON 文本；序列化失败时退化为 Map.toString，绝不抛异常打断组装。 */
    private static String argumentsJson(ToolCall tc) {
        if (tc == null || tc.getArguments() == null) {
            return "{}";
        }
        try {
            return MAPPER.writeValueAsString(tc.getArguments());
        } catch (JsonProcessingException e) {
            log.debug("serialize tool arguments failed: {}", e.getMessage());
            return String.valueOf(tc.getArguments());
        }
    }

    /** 工具结果截断：超出 maxToolResultChars 时保留前 N 字并加标记。 */
    private String truncate(String content) {
        if (content.length() <= maxToolResultChars) {
            return content;
        }
        return content.substring(0, maxToolResultChars) + TRUNCATED_SUFFIX;
    }

    // ==================================================================== 裁剪 rule a：条数

    /**
     * rule a：总条数不超过 maxContextTurns × 2（近似）。
     * 只能丢"非 system"消息（system 与历史摘要永不丢弃）；
     * 且保留最近 1 条 USER_INPUT 及其之后的所有消息（当前问题与追问都在这里）。
     */
    private void trimByCount(List<ChatMessage> chat, List<MessageType> kinds) {
        int maxContextTurns = config.getMaxContextTurns();
        if (maxContextTurns <= 0) {
            return;                                                       // <=0 视为不限制
        }
        int maxTotal = maxContextTurns * 2;
        if (chat.size() <= maxTotal) {
            return;                                                       // 没超，什么都不做
        }

        int head = leadingSystemCount(kinds);
        int lastUser = lastIndex(kinds, MessageType.USER_INPUT);
        // 保护线：最近 1 条 USER_INPUT 及其之后必须保留（允许因此略微超限）
        int protectedFrom = (lastUser >= head) ? lastUser : Math.max(head, chat.size() - 1);

        // 要裁到 maxTotal，只能从 head 之后开始裁：需要丢 (chat.size() - maxTotal) 条
        int cut = head + (chat.size() - maxTotal);
        if (cut > protectedFrom) {
            cut = protectedFrom;                                          // 不能越过保护线
        }
        if (cut <= head) {
            return;                                                       // 只能靠丢 system 才够 → 放弃
        }

        // 成对约束：切点落在 TOOL_RESULT 上，说明它的 TOOL_CALL 正好被裁掉 → 连结果一起裁
        while (cut < chat.size() && kinds.get(cut) == MessageType.TOOL_RESULT) {
            cut++;
        }

        removeRange(chat, kinds, head, cut);
        log.debug("trim by count: kept {} messages (maxTotal={})", chat.size(), maxTotal);
    }

    // ==================================================================== 裁剪 rule b：字符

    /**
     * rule b：总字符数不超过 maxContextChars。
     * 淘汰优先级：最旧的 Thought → 最旧的工具单元（调用+结果成对丢）→ 最旧的成对问答（整轮丢）。
     * 全部淘汰完仍超限时，保住当前轮（最后一条 USER_INPUT 及其之后）并允许超限。
     */
    private void trimByChars(List<ChatMessage> chat, List<MessageType> kinds) {
        int maxChars = config.getMaxContextChars();
        if (maxChars <= 0) {
            return;                                                       // <=0 视为不限制
        }
        while (totalChars(chat) > maxChars) {
            int head = leadingSystemCount(kinds);
            int lastUser = lastIndex(kinds, MessageType.USER_INPUT);

            // 优先级 1：最旧的 Thought（内部中间态，信息价值最低）
            if (removeOldestThought(chat, kinds, head)) {
                log.debug("drop thought to fit maxContextChars={}", maxChars);
                continue;
            }
            // 优先级 2：最旧的工具单元（TOOL_CALL + TOOL_RESULT 一起丢，配对不拆）
            if (removeOldestToolUnit(chat, kinds, head, lastUser)) {
                log.debug("drop tool unit to fit maxContextChars={}", maxChars);
                continue;
            }
            // 优先级 3：最旧的成对问答（该轮整块丢，避免留下半截轮次）
            if (removeOldestQaBlock(chat, kinds, head, lastUser)) {
                log.debug("drop oldest qa block to fit maxContextChars={}", maxChars);
                continue;
            }
            // 没得丢了：保住当前轮，允许超限（打印日志说明）
            log.debug("context still exceeds maxContextChars={}, keep current turn as is", maxChars);
            break;
        }
    }

    /** 优先级 1：丢最旧的 Thought（不丢最后一条，避免削掉当前轮收尾消息）。 */
    private static boolean removeOldestThought(List<ChatMessage> chat, List<MessageType> kinds, int head) {
        for (int i = head; i < chat.size() - 1; i++) {
            if (kinds.get(i) == MessageType.THOUGHT) {
                chat.remove(i);
                kinds.remove(i);
                return true;
            }
        }
        return false;
    }

    /** 优先级 2：丢最旧的工具单元；不动当前轮（lastUser 及其之后）。 */
    private static boolean removeOldestToolUnit(List<ChatMessage> chat, List<MessageType> kinds,
                                                int head, int lastUser) {
        if (chat.size() - head <= 1) {
            return false;                                                 // 至少保留 1 条业务消息
        }
        int upper = (lastUser >= 0) ? lastUser : chat.size();
        for (int i = head; i < upper && i < chat.size(); i++) {
            if (kinds.get(i) != MessageType.TOOL_CALL) {
                continue;
            }
            int result = findToolResult(kinds, i + 1, upper);
            int blockSize = (result >= 0) ? (result - i + 1) : 1;
            if (chat.size() - head - blockSize < 1) {
                return false;                                             // 丢完就空了 → 放弃
            }
            if (result >= 0) {
                removeRange(chat, kinds, i, result + 1);                  // 调用+结果整段丢
            } else {
                chat.remove(i);                                           // 没有结果的调用，单独丢
                kinds.remove(i);
            }
            return true;
        }
        return false;
    }

    /** 在 [from, toExclusive) 内找该调用对应的 TOOL_RESULT；跨到下一轮（遇到 USER_INPUT）视为没有。 */
    private static int findToolResult(List<MessageType> kinds, int from, int toExclusive) {
        int end = Math.min(toExclusive, kinds.size());
        for (int i = from; i < end; i++) {
            if (kinds.get(i) == MessageType.USER_INPUT) {
                return -1;
            }
            if (kinds.get(i) == MessageType.TOOL_RESULT) {
                return i;
            }
        }
        return -1;
    }

    /** 优先级 3：丢最旧的成对问答（从该轮 USER_INPUT 到下一个 USER_INPUT 之前整块丢）。 */
    private static boolean removeOldestQaBlock(List<ChatMessage> chat, List<MessageType> kinds,
                                               int head, int lastUser) {
        if (chat.size() - head <= 1) {
            return false;
        }
        for (int i = head; i < chat.size(); i++) {
            if (kinds.get(i) != MessageType.USER_INPUT) {
                continue;
            }
            if (i == lastUser) {
                return false;                                             // 已经到当前轮了，没有更旧的轮次
            }
            int end = i + 1;
            while (end < chat.size() && kinds.get(end) != MessageType.USER_INPUT) {
                end++;                                                    // 该轮整块 = [i, end)
            }
            int blockSize = end - i;
            if (chat.size() - head - blockSize < 1) {
                return false;
            }
            removeRange(chat, kinds, i, end);
            return true;
        }
        return false;
    }

    /** 兜底：删掉所有"没有前一条 TOOL_CALL 的孤立 TOOL_RESULT"（等于把这一对整体删掉）。 */
    private static void enforceToolPairing(List<ChatMessage> chat, List<MessageType> kinds) {
        for (int i = chat.size() - 1; i >= 0; i--) {
            if (kinds.get(i) == MessageType.TOOL_RESULT
                    && (i == 0 || kinds.get(i - 1) != MessageType.TOOL_CALL)) {
                chat.remove(i);
                kinds.remove(i);
            }
        }
    }

    // ==================================================================== 索引小工具

    /** 前导的 system / 历史摘要条数（kinds 为 null 的条目）。 */
    private static int leadingSystemCount(List<MessageType> kinds) {
        int i = 0;
        while (i < kinds.size() && kinds.get(i) == null) {
            i++;
        }
        return i;
    }

    private static int lastIndex(List<MessageType> kinds, MessageType type) {
        for (int i = kinds.size() - 1; i >= 0; i--) {
            if (kinds.get(i) == type) {
                return i;
            }
        }
        return -1;
    }

    private static int totalChars(List<ChatMessage> chat) {
        int total = 0;
        for (ChatMessage cm : chat) {
            if (cm != null && cm.getContent() != null) {
                total += cm.getContent().length();
            }
        }
        return total;
    }

    /** 删除 [from, toExclusive) 区间（从后往前删，避免索引位移）。 */
    private static void removeRange(List<ChatMessage> chat, List<MessageType> kinds, int from, int toExclusive) {
        for (int i = toExclusive - 1; i >= from; i--) {
            chat.remove(i);
            kinds.remove(i);
        }
    }
}