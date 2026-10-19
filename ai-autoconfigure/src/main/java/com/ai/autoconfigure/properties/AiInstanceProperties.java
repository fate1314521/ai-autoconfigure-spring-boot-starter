package com.ai.autoconfigure.properties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多实例配置属性（单个实例）
 * <p>
 * 通过 {@code spring.ai.custom.instances.<name>} 配置多个 AI 实例，
 * 全部字段为包装类型：未配置（null）时继承全局同名配置，配置后覆盖全局配置。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiInstanceProperties {

    /** 模型厂商: openai / deepseek / qwen / ollama（覆盖全局 provider） */
    private String provider;

    /** API 密钥（覆盖全局 api-key） */
    private String apiKey;

    /** 服务基础地址（覆盖全局 base-url） */
    private String baseUrl;

    /** 模型名称（覆盖全局 model-name） */
    private String modelName;

    /** HTTP 超时毫秒（覆盖全局 timeout） */
    private Integer timeout;

    /** 连接池最大连接数。注意: HTTP 连接池由主客户端与全部实例共享（超时代理才按实例请求级生效），池大小仅由全局 max-connect 初始化，实例级配置不改变池大小 */
    private Integer maxConnect;

    /** 单次回复 token 上限（覆盖全局 max-tokens） */
    private Integer maxTokens;

    /** 温度参数（覆盖全局 temperature） */
    private Double temperature;

    /** 是否启用思考模式（覆盖全局 thinking.enable） */
    private Boolean thinking;

    /** 实例级自定义参数，合并进该实例所有请求体（覆盖全局 custom-params 中的同名键） */
    private Map<String, Object> customParams;

    /**
     * 以全局配置为基底，应用本实例的覆盖项，生成该实例的最终生效配置
     * <p>注意：thinking 做深拷贝（实例覆盖时不能污染全局共享对象），其余子配置为只读共享</p>
     *
     * @param global 全局配置
     * @return 合并后的实例配置（新对象）
     */
    public AiCustomProperties mergeTo(AiCustomProperties global) {
        AiCustomProperties merged = new AiCustomProperties();
        // 1. 继承全局配置
        merged.setEnable(global.isEnable());
        merged.setProvider(global.getProvider());
        merged.setApiKey(global.getApiKey());
        merged.setBaseUrl(global.getBaseUrl());
        merged.setModelName(global.getModelName());
        merged.setTimeout(global.getTimeout());
        merged.setMaxConnect(global.getMaxConnect());
        merged.setProxy(global.getProxy());
        merged.setStream(global.getStream());
        merged.setMaxTokens(global.getMaxTokens());
        merged.setTemperature(global.getTemperature());
        merged.setRetry(global.getRetry());
        merged.setLogRequest(global.isLogRequest());
        merged.setLogResponse(global.isLogResponse());
        merged.setAuthHeader(global.getAuthHeader());
        merged.setAuthValuePrefix(global.getAuthValuePrefix());
        merged.setDefaultSessionId(global.getDefaultSessionId());
        merged.setCustomParams(global.getCustomParams());
        merged.setTemplates(global.getTemplates());
        merged.setEmbedding(global.getEmbedding());
        // HistoryProperties 深拷贝（与 ThinkingProperties 一致，避免实例配置污染全局共享对象）
        HistoryProperties mergedHistory = new HistoryProperties();
        if (global.getHistory() != null) {
            mergedHistory.setType(global.getHistory().getType());
            mergedHistory.setTtl(global.getHistory().getTtl());
            mergedHistory.setKeyPrefix(global.getHistory().getKeyPrefix());
            mergedHistory.setMaxMessages(global.getHistory().getMaxMessages());
            mergedHistory.setMaxContextTokens(global.getHistory().getMaxContextTokens());
        }
        merged.setHistory(mergedHistory);
        merged.setSecurity(global.getSecurity());
        // 2. thinking 深拷贝后应用实例覆盖（实例覆盖只作用于本实例，不影响全局配置对象）
        ThinkingProperties mergedThinking = new ThinkingProperties();
        if (global.getThinking() != null) {
            mergedThinking.setEnable(global.getThinking().getEnable());
            mergedThinking.setLevel(global.getThinking().getLevel());
        }
        if (thinking != null) {
            mergedThinking.setEnable(thinking);
        }
        merged.setThinking(mergedThinking);
        // 3. 应用实例其余覆盖项（null 表示未配置，不覆盖）
        if (provider != null) {
            merged.setProvider(provider);
        }
        if (apiKey != null) {
            merged.setApiKey(apiKey);
        }
        if (baseUrl != null) {
            merged.setBaseUrl(baseUrl);
        }
        if (modelName != null) {
            merged.setModelName(modelName);
        }
        if (timeout != null) {
            merged.setTimeout(timeout);
        }
        if (maxConnect != null) {
            merged.setMaxConnect(maxConnect);
        }
        if (maxTokens != null) {
            merged.setMaxTokens(maxTokens);
        }
        if (temperature != null) {
            merged.setTemperature(temperature);
        }
        if (customParams != null && !customParams.isEmpty()) {
            Map<String, Object> params = new LinkedHashMap<>();
            if (global.getCustomParams() != null) {
                params.putAll(global.getCustomParams());
            }
            params.putAll(customParams);
            merged.setCustomParams(params);
        }
        return merged;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public Integer getTimeout() {
        return timeout;
    }

    public void setTimeout(Integer timeout) {
        this.timeout = timeout;
    }

    public Integer getMaxConnect() {
        return maxConnect;
    }

    public void setMaxConnect(Integer maxConnect) {
        this.maxConnect = maxConnect;
    }

    public Integer getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(Integer maxTokens) {
        this.maxTokens = maxTokens;
    }

    public Double getTemperature() {
        return temperature;
    }

    public void setTemperature(Double temperature) {
        this.temperature = temperature;
    }

    public Boolean getThinking() {
        return thinking;
    }

    public void setThinking(Boolean thinking) {
        this.thinking = thinking;
    }

    public Map<String, Object> getCustomParams() {
        return customParams;
    }

    public void setCustomParams(Map<String, Object> customParams) {
        this.customParams = customParams;
    }
}
