package com.ai.autoconfigure.client;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.adapter.DeepSeekAdapter;
import com.ai.autoconfigure.adapter.OllamaAdapter;
import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.adapter.QwenAdapter;
import com.ai.autoconfigure.adapter.VolcEngineAdapter;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.interceptor.AiRequestInterceptor;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.ai.autoconfigure.security.AiSecurityService;
import com.ai.autoconfigure.template.AiPromptTemplateRegistry;
import com.ai.autoconfigure.vector.AiEmbeddingAdapter;
import com.ai.autoconfigure.vector.OllamaEmbeddingAdapter;
import com.ai.autoconfigure.vector.OpenAiEmbeddingAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * AI 客户端工厂
 * <p>
 * 统一负责：厂商适配器创建、嵌入适配器创建、DefaultAiClient 组装。
 * 多实例场景下每个实例根据合并后的配置独立创建适配器与客户端。
 * </p>
 * <p>
 * 自定义厂商优先通过 {@link com.ai.autoconfigure.adapter.AiProviderAdapterRegistry}
 * 注册扩展（业务方声明 AiProviderAdapter Bean 即可），本工厂保留内置厂商的直接创建能力。
 * </p>
 *
 * @author ai-autoconfigure
 */
public final class AiClientFactory {

    private AiClientFactory() {
        // 工具类禁止实例化
    }

    /**
     * 创建全部内置厂商适配器（用于初始化 {@link com.ai.autoconfigure.adapter.AiProviderAdapterRegistry}）
     *
     * @return 内置适配器列表：openai / deepseek / qwen / ollama / volcengine
     */
    public static List<AiProviderAdapter> createBuiltInAdapters() {
        return new ArrayList<>(Arrays.asList(
                new OpenAiAdapter(), new DeepSeekAdapter(), new QwenAdapter(),
                new OllamaAdapter(), new VolcEngineAdapter()));
    }

    /**
     * 根据厂商名创建内置聊天适配器
     * <p>
     * 自定义厂商不走此方法，请通过 {@link com.ai.autoconfigure.adapter.AiProviderAdapterRegistry} 注册。
     * </p>
     *
     * @param provider 厂商标识：openai / deepseek / qwen / ollama / volcengine
     * @return 适配器实例
     * @throws AiException 不支持的内置厂商时抛出
     */
    public static AiProviderAdapter createAdapter(String provider) {
        String normalized = provider == null ? "openai" : provider.toLowerCase().trim();
        switch (normalized) {
            case "openai":
                return new OpenAiAdapter();
            case "deepseek":
                return new DeepSeekAdapter();
            case "qwen":
                return new QwenAdapter();
            case "ollama":
                return new OllamaAdapter();
            case "volcengine":
                return new VolcEngineAdapter();
            default:
                throw new AiException("AI_PROVIDER_UNSUPPORTED",
                        "不支持的 provider: " + provider + "，当前支持: openai / deepseek / qwen / ollama / volcengine");
        }
    }

    /**
     * 根据配置创建嵌入适配器（未启用或未配置嵌入模型时返回 null）
     * <p>
     * 内置厂商（openai / qwen / volcengine）兼容 OpenAI embeddings 协议自动创建，
     * ollama 使用独立协议实现；DeepSeek 官方 API 未提供 embeddings 接口（详见 api-docs.deepseek.com），
     * 与自定义厂商一样不做猜测，需业务方注册 {@link AiEmbeddingAdapter} Bean
     * （兼容 OpenAI 协议时可直接注册 OpenAiEmbeddingAdapter）。
     * </p>
     * <p>
     * 注意：火山方舟多模态向量化模型（doubao-embedding-vision）不兼容 OpenAI 协议，
     * 需使用方舟 SDK，本方法仅支持旧版文本向量化模型。
     * </p>
     *
     * @param props 配置属性
     * @return 嵌入适配器，未启用或协议未知时为 null
     */
    public static AiEmbeddingAdapter createEmbeddingAdapter(AiCustomProperties props) {
        if (props.getEmbedding() == null || !props.getEmbedding().isEnable()
                || props.getEmbedding().getModelName() == null || props.getEmbedding().getModelName().isEmpty()) {
            return null;
        }
        String provider = props.getProvider() == null ? "openai" : props.getProvider().toLowerCase().trim();
        if ("ollama".equals(provider)) {
            return new OllamaEmbeddingAdapter();
        }
        if ("openai".equals(provider) || "qwen".equals(provider) || "volcengine".equals(provider)) {
            // openai / qwen / volcengine 兼容 OpenAI embeddings 协议
            // 注：火山方舟多模态向量化模型（doubao-embedding-vision）不兼容 OpenAI 协议，
            //     如需使用请通过 AiEmbeddingAdapter Bean 自行注册
            return new OpenAiEmbeddingAdapter();
        }
        // deepseek 及自定义厂商：官方无 embeddings 接口或协议未知，需业务方注册 AiEmbeddingAdapter Bean
        return null;
    }

    /**
     * 组装一个 AiClient 实例
     *
     * @param props            该实例的最终生效配置
     * @param adapter          聊天适配器
     * @param httpClient       共享 HTTP 客户端（连接池/代理全局复用，超时按请求级配置）
     * @param historyRepository 会话历史仓库
     * @param interceptors     请求拦截器列表
     * @param objectMapper     JSON 序列化器（复用 Spring 上下文的）
     * @return AiClient 实例
     */
    public static AiClient create(AiCustomProperties props,
                                  AiProviderAdapter adapter,
                                  CloseableHttpClient httpClient,
                                  AiHistoryRepository historyRepository,
                                  List<AiRequestInterceptor> interceptors,
                                  ObjectMapper objectMapper,
                                  AiPromptTemplateRegistry templateRegistry,
                                  AiSecurityService securityService) {
        DefaultAiClient client = new DefaultAiClient(adapter, createEmbeddingAdapter(props), props,
                httpClient, historyRepository, interceptors, objectMapper, templateRegistry, securityService);
        // 工厂创建的对象不经 Spring 生命周期，需手动触发启动校验（api-key/base-url/参数范围），
        // 保证多实例与主客户端具备相同的配置校验与 ollama 默认地址回退
        client.afterPropertiesSet();
        return client;
    }
}
