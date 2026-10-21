package com.ai.autoconfigure.repository;

import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.HistoryProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Redis 会话历史持久化实现
 * <p>
 * 基于 Redis List 结构按会话存储消息：
 * <ul>
 *     <li>key: {key-prefix}{sessionId}，value: 消息 JSON 列表</li>
 *     <li>RPUSH 追加，LRANGE 读取，超限 LTRIM 裁剪最旧消息</li>
 *     <li>支持 TTL 过期自动清理</li>
 * </ul>
 * 需要项目引入 spring-boot-starter-data-redis，并通过
 * {@code spring.ai.custom.history.type=redis} 启用。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class RedisAiHistoryRepository implements AiHistoryRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisAiHistoryRepository.class);

    /** 默认 key 前缀 */
    public static final String DEFAULT_KEY_PREFIX = "spring:ai:custom:history:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String keyPrefix;
    private final Duration ttl;
    private final int maxMessages;
    private final AiCustomProperties properties;

    public RedisAiHistoryRepository(StringRedisTemplate redisTemplate, AiCustomProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        HistoryProperties history = properties.getHistory();
        this.keyPrefix = history != null && history.getKeyPrefix() != null && !history.getKeyPrefix().isEmpty()
                ? history.getKeyPrefix() : DEFAULT_KEY_PREFIX;
        this.ttl = history != null && history.getTtl() != null && history.getTtl().toMillis() > 0
                ? history.getTtl() : null;
        this.maxMessages = history != null ? history.getMaxMessages() : 0;
    }

    @Override
    public List<AiMessage> getHistory(String sessionId) {
        String key = buildKey(sessionId);
        List<String> rawList = redisTemplate.opsForList().range(key, 0, -1);
        List<AiMessage> messages = new ArrayList<>();
        if (rawList == null || rawList.isEmpty()) {
            return messages;
        }
        for (String raw : rawList) {
            try {
                messages.add(objectMapper.readValue(raw, AiMessage.class));
            } catch (Exception e) {
                // 单条消息损坏时跳过，不影响其余历史
                log.warn("Redis 会话历史反序列化失败，已跳过: {}", e.getMessage());
            }
        }
        return messages;
    }

    @Override
    public void append(String sessionId, AiMessage message) {
        try {
            String key = buildKey(sessionId);
            redisTemplate.opsForList().rightPush(key, objectMapper.writeValueAsString(message));
            if (maxMessages > 0) {
                // 仅保留最近 maxMessages 条消息
                redisTemplate.opsForList().trim(key, -maxMessages, -1);
            }
            if (ttl != null) {
                redisTemplate.expire(key, ttl);
            }
        } catch (Exception e) {
            log.warn("Redis 会话历史写入失败: {}", e.getMessage());
        }
    }

    @Override
    public void clear(String sessionId) {
        redisTemplate.delete(buildKey(sessionId));
    }

    private String buildKey(String sessionId) {
        return keyPrefix + (sessionId != null && !sessionId.isEmpty() ? sessionId : properties.getDefaultSessionId());
    }
}
