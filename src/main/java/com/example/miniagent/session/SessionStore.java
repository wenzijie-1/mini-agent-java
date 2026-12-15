package com.example.miniagent.session;

import com.example.miniagent.domain.Session;

import java.util.List;
import java.util.Optional;

/**
 * 会话存储抽象：内存实现用于单进程调试，文件实现用于“关掉程序再打开还能接续”。
 *
 * <p>契约要点：
 * <ul>
 *   <li>{@link #getOrCreate(String, String)} 对同一 sessionId 必须返回“同一个会话语义”的对象（内存实现要求同一实例）；</li>
 *   <li>{@link #save(Session)} 必须保证会话状态可被后续读取（文件实现要求立即落盘）；</li>
 *   <li>不同 sessionId 的 messages 必须物理隔离，禁止共享同一个 List 实例。</li>
 * </ul>
 */
public interface SessionStore {

    /**
     * 取出会话；不存在则按给定 sessionId、userId 创建并（对持久化实现）写入存储。
     */
    Session getOrCreate(String sessionId, String userId);

    /**
     * 只查询，不创建。
     */
    Optional<Session> find(String sessionId);

    /**
     * 保存会话（覆盖式）。
     */
    void save(Session session);

    /**
     * 列出某用户的全部会话，按 createdAt 升序。
     */
    List<Session> listByUser(String userId);
}