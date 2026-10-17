package com.ai.autoconfigure.properties;

import java.time.Duration;

/**
 * 会话历史存储配置属性
 *
 * @author ai-autoconfigure
 */
public class HistoryProperties {

    /** 存储类型：memory（默认，内存实现）/ redis（Redis 持久化，需引入 spring-boot-starter-data-redis） */
    private String type = "memory";

    /** Redis 存储过期时间，默认 7 天；设为 0 表示不过期 */
    private Duration ttl = Duration.ofDays(7);

    /** Redis key 前缀，实际 key 为 keyPrefix + sessionId */
    private String keyPrefix = "spring:ai:custom:history:";

    /** 每个会话保留的最大消息条数（超出后裁剪最旧消息），0 表示不限制 */
    private int maxMessages = 100;

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public void setKeyPrefix(String keyPrefix) {
        this.keyPrefix = keyPrefix;
    }

    public int getMaxMessages() {
        return maxMessages;
    }

    public void setMaxMessages(int maxMessages) {
        this.maxMessages = maxMessages;
    }
}
