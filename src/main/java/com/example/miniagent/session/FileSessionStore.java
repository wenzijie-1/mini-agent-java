package com.example.miniagent.session;

import com.example.miniagent.domain.Session;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 文件持久化会话存储：一个会话一个 {sessionId}.json。
 *
 * <p>设计要点：
 * <ul>
 *   <li>惰性加载 + 内存缓存：只在 find/getOrCreate 时读盘，读到的对象放入 cache；</li>
 *   <li>时间字段是 long，不需要 JavaTimeModule，因此不额外引入 jackson-datatype-jsr310；</li>
 *   <li>Role / MessageType 是枚举，Jackson 默认按枚举名（USER / TOOL_CALL）读写；</li>
 *   <li>文件损坏只记 WARN，不抛异常，直接当作新会话处理；</li>
 *   <li>写盘先写 .tmp 再原子改名，避免“写一半”产生半截 JSON；</li>
 *   <li>domain.Session 字段是 private，读写一律走 getter/setter。</li>
 * </ul>
 */
public class FileSessionStore implements SessionStore {

    private static final Logger log = LoggerFactory.getLogger(FileSessionStore.class);

    private static final String SUFFIX = ".json";
    private static final String TMP_SUFFIX = ".json.tmp";

    private final Path dir;
    private final ObjectMapper mapper;
    private final ConcurrentHashMap<String, Session> cache = new ConcurrentHashMap<>();

    public FileSessionStore(String directory) {
        this(Paths.get(directory));
    }

    public FileSessionStore(Path directory) {
        this.dir = directory.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.dir);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建会话目录: " + this.dir, e);
        }
        this.mapper = newMapper();
        log.info("会话持久化目录: {}", this.dir);
    }

    /**
     * 构建 ObjectMapper：逐条 set，比链式调用更好定位编译问题。
     * 只保留 3 个必要开关：
     * 1) 字段级可见——domain 的类即使只有 private 字段、没写 getter/setter 也能读写；
     * 2) 忽略未知属性——以后给 Session/Message 加字段，旧 json 仍能读；
     * 3) 输出缩进——方便肉眼检查 json。
     * 不再使用 ACCEPT_CASE_INSENSITIVE_ENUMS（枚举按名字读写，大小写天然一致），
     * 也不再使用 FAIL_ON_EMPTY_BEANS（本项目不会序列化“无任何属性”的 Bean）。
     */
    private static ObjectMapper newMapper() {
        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY);
        objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        objectMapper.enable(SerializationFeature.INDENT_OUTPUT);
        return objectMapper;
    }

    // ---------------------------------------------------------------- 对外接口

    @Override
    public Session getOrCreate(String sessionId, String userId) {
        Objects.requireNonNull(sessionId, "sessionId 不能为空");
        Objects.requireNonNull(userId, "userId 不能为空");

        Session cached = cache.get(sessionId);
        if (cached != null) {
            return cached;
        }

        Optional<Session> loaded = loadFromDisk(sessionId);
        Session session;
        if (loaded.isPresent()) {
            session = loaded.get();
            if (!Objects.equals(session.getUserId(), userId)) {
                log.warn("会话 {} 磁盘 userId={} 与请求 userId={} 不一致，以磁盘内容为准",
                        sessionId, session.getUserId(), userId);
            }
        } else {
            session = newSession(sessionId, userId);
        }

        Session previous = cache.putIfAbsent(sessionId, session);
        if (previous != null) {
            return previous;
        }
        if (loaded.isEmpty()) {
            // 新会话：立刻落盘，保证进程重启后仍能读到
            writeToDisk(session);
        }
        return session;
    }

    @Override
    public Optional<Session> find(String sessionId) {
        if (sessionId == null) {
            return Optional.empty();
        }
        Session cached = cache.get(sessionId);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<Session> loaded = loadFromDisk(sessionId);
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        Session session = loaded.get();
        Session previous = cache.putIfAbsent(sessionId, session);
        return Optional.of(previous != null ? previous : session);
    }

    @Override
    public void save(Session session) {
        Objects.requireNonNull(session, "session 不能为空");
        String sessionId = session.getSessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session.sessionId 不能为空");
        }
        cache.put(sessionId, session);
        writeToDisk(session);
        log.debug("会话已落盘: {} (messages={})", sessionId, messageCount(session));
    }

    @Override
    public List<Session> listByUser(String userId) {
        List<Session> result = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(SUFFIX))
                    .map(name -> name.substring(0, name.length() - SUFFIX.length()))
                    .forEach(id -> find(id).ifPresent(result::add));
        } catch (IOException e) {
            log.warn("扫描会话目录失败: {} (原因: {})", dir, e.getMessage());
        }
        return result.stream()
                .filter(s -> Objects.equals(s.getUserId(), userId))
                .sorted(Comparator.comparingLong(Session::getCreatedAt))
                .collect(Collectors.toList());
    }

    // ---------------------------------------------------------------- 磁盘读写（完整实现）

    /**
     * 从 {sessionId}.json 读取会话。
     * 文件不存在、内容为空、JSON 损坏，一律返回 Optional.empty()，只记 WARN，绝不抛异常。
     */
    private Optional<Session> loadFromDisk(String sessionId) {
        Path file = fileOf(sessionId);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            Session session = mapper.readValue(file.toFile(), Session.class);
            if (session == null) {
                log.warn("会话文件内容为空，按新会话处理: {}", file);
                return Optional.empty();
            }
            // 以“请求的 sessionId”为准，避免文件名与文件内容被改乱时串号
            session.setSessionId(sessionId);
            if (session.getMessages() == null) {
                session.setMessages(new ArrayList<>());
            }
            if (session.getContextSummary() == null) {
                session.setContextSummary("");
            }
            log.debug("从磁盘加载会话: {} (messages={})", sessionId, messageCount(session));
            return Optional.of(session);
        } catch (Exception e) {
            log.warn("会话文件读取失败，按新会话处理: {} (原因: {})", file, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 序列化并写入 {sessionId}.json：先写 .json.tmp，再原子改名，失败时清理临时文件。
     */
    private void writeToDisk(Session session) {
        Path target = fileOf(session.getSessionId());
        Path tmp = dir.resolve(safeName(session.getSessionId()) + TMP_SUFFIX);
        try {
            mapper.writeValue(tmp.toFile(), session);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // 某些文件系统不支持原子改名：退化为普通覆盖
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.error("会话写入失败: {}", target, e);
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException cleanupError) {
                log.warn("清理临时文件失败: {}", tmp);
            }
            throw new IllegalStateException("会话持久化失败: " + target, e);
        }
    }

    // ---------------------------------------------------------------- 辅助方法

    private Path fileOf(String sessionId) {
        return dir.resolve(safeName(sessionId) + SUFFIX);
    }

    /**
     * 只保留字母、数字、下划线、中划线，防止 sessionId 里出现 ../ 造成目录穿越。
     */
    private String safeName(String sessionId) {
        return sessionId.replaceAll("[^a-zA-Z0-9_\\-]", "_");
    }

    private int messageCount(Session session) {
        return session.getMessages() == null ? 0 : session.getMessages().size();
    }

    private Session newSession(String sessionId, String userId) {
        return new Session(sessionId, userId, new ArrayList<>(), "", 0, System.currentTimeMillis());
    }
}