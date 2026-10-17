package com.ai.autoconfigure.repository;

import com.ai.autoconfigure.model.AiMessage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 内存实现的会话历史仓库
 * <p>
 * 默认实现，使用 ConcurrentHashMap + CopyOnWriteArrayList 保证线程安全。
 * 适合开发/测试环境，生产环境建议替换为 Redis 等持久化实现。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class InMemoryAiHistoryRepository implements AiHistoryRepository {

    private final Map<String, List<AiMessage>> store = new ConcurrentHashMap<>();

    /** 每会话保留的最大消息条数（history.max-messages），超出裁剪最旧消息，0 表示不限制 */
    private final int maxMessages;

    public InMemoryAiHistoryRepository() {
        this(0);
    }

    /**
     * @param maxMessages 每会话保留的最大消息条数，超出后裁剪最旧消息（与 Redis 实现的
     *                    history.max-messages 裁剪行为对齐），0 表示不限制
     */
    public InMemoryAiHistoryRepository(int maxMessages) {
        this.maxMessages = maxMessages;
    }

    @Override
    public List<AiMessage> getHistory(String sessionId) {
        List<AiMessage> history = store.get(sessionId);
        // 返回防御性副本，避免调用方修改内部存储
        return history != null ? new ArrayList<>(history) : Collections.emptyList();
    }

    @Override
    public void append(String sessionId, AiMessage message) {
        List<AiMessage> list = store.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>());
        list.add(message);
        if (maxMessages > 0 && list.size() > maxMessages) {
            // 裁剪最旧消息，仅保留最近 maxMessages 条（与 Redis 实现的 LTRIM 行为一致）
            list.subList(0, list.size() - maxMessages).clear();
        }
    }

    @Override
    public void clear(String sessionId) {
        store.remove(sessionId);
    }
}
