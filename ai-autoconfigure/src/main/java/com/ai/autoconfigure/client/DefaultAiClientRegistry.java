package com.ai.autoconfigure.client;

import com.ai.autoconfigure.exception.AiException;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * AI 多实例注册表默认实现
 *
 * @author ai-autoconfigure
 */
public class DefaultAiClientRegistry implements AiClientRegistry {

    private final Map<String, AiClient> clients;

    /**
     * @param defaultClient 主客户端（全局配置构建）
     * @param instances     多实例客户端（实例名 -> 客户端）
     */
    public DefaultAiClientRegistry(AiClient defaultClient, Map<String, AiClient> instances) {
        Map<String, AiClient> registry = new LinkedHashMap<>();
        registry.put(DEFAULT_CLIENT_NAME, defaultClient);
        if (instances != null) {
            registry.putAll(instances);
        }
        this.clients = Collections.unmodifiableMap(registry);
    }

    @Override
    public AiClient getClient(String name) {
        AiClient client = clients.get(name);
        if (client == null) {
            throw new AiException("AI_INSTANCE_NOT_FOUND",
                    "AI 实例不存在: " + name + "，已注册实例: " + clients.keySet());
        }
        return client;
    }

    @Override
    public AiClient getDefaultClient() {
        return clients.get(DEFAULT_CLIENT_NAME);
    }

    @Override
    public Map<String, AiClient> getAllClients() {
        return clients;
    }

    @Override
    public Set<String> getInstanceNames() {
        return clients.keySet();
    }
}
