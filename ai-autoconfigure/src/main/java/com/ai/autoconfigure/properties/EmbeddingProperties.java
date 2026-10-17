package com.ai.autoconfigure.properties;

/**
 * 向量嵌入配置属性
 * <p>
 * 配置 embedding.model-name 后即可启用文本向量化能力（{@code AiClient#embed}）。
 * base-url / api-key 未配置时自动回退使用全局配置。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class EmbeddingProperties {

    /** 是否启用向量嵌入能力，默认 true（实际生效还需配置 model-name） */
    private boolean enable = true;

    /** 嵌入模型名称，如 text-embedding-3-small / text-embedding-v3 / bge-m3；为空则禁用嵌入能力 */
    private String modelName;

    /** 嵌入服务基础地址（可选，默认使用全局 base-url） */
    private String baseUrl;

    /** 嵌入服务 API 密钥（可选，默认使用全局 api-key） */
    private String apiKey;

    public boolean isEnable() {
        return enable;
    }

    public void setEnable(boolean enable) {
        this.enable = enable;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }
}
