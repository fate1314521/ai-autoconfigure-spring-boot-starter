package com.ai.autoconfigure.client;

import com.ai.autoconfigure.exception.AiException;

import java.util.Map;
import java.util.Set;

/**
 * AI 多实例注册表
 * <p>
 * 一个项目可同时配置多个不同 AI 账号 / 模型（spring.ai.custom.instances.<name>），
 * 通过实例名动态选择客户端；默认主客户端以 "default" 名称注册。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiClientRegistry {

    /** 默认主客户端在注册表中的名称 */
    String DEFAULT_CLIENT_NAME = "default";

    /**
     * 按实例名获取客户端
     *
     * @param name 实例名（yml 中 spring.ai.custom.instances 下的键，或 default）
     * @return 对应的 AiClient
     * @throws AiException 实例不存在时抛出
     */
    AiClient getClient(String name);

    /**
     * 获取默认主客户端（全局配置构建的实例）
     *
     * @return 主 AiClient
     */
    AiClient getDefaultClient();

    /**
     * 获取所有已注册客户端（含 default 与全部 instances）
     *
     * @return 实例名 -> 客户端
     */
    Map<String, AiClient> getAllClients();

    /**
     * 获取所有实例名（含 default）
     *
     * @return 实例名集合
     */
    Set<String> getInstanceNames();
}
