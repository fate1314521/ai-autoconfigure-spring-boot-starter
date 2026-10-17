package com.ai.autoconfigure.repository;

import com.ai.autoconfigure.model.AiMessage;

import java.util.List;

/**
 * AI 会话历史持久化扩展点
 * <p>
 * 默认提供内存实现（InMemoryAiHistoryRepository），
 * 业务方可自行实现 Redis/Mongo 等持久化方案，
 * 只需实现此接口并注册为 Spring Bean 即可覆盖默认实现。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiHistoryRepository {

    /**
     * 获取指定会话的历史消息
     *
     * @param sessionId 会话ID
     * @return 历史消息列表，不存在时返回空列表
     */
    List<AiMessage> getHistory(String sessionId);

    /**
     * 追加一条消息到指定会话历史
     *
     * @param sessionId 会话ID
     * @param message   消息
     */
    void append(String sessionId, AiMessage message);

    /**
     * 清空指定会话的历史记录
     *
     * @param sessionId 会话ID
     */
    void clear(String sessionId);
}
