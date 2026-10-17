package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.AiCustomProperties;

import java.util.List;
import java.util.Map;

/**
 * 向量嵌入适配器接口
 * <p>
 * 负责文本向量化请求的协议构建与响应解析，
 * 默认提供 OpenAI 兼容实现（openai / qwen 等）与 Ollama 实现。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiEmbeddingAdapter {

    /**
     * 获取厂商名称
     *
     * @return 厂商标识
     */
    String getProviderName();

    /**
     * 构建嵌入请求完整端点
     *
     * @param props 配置属性
     * @return 完整请求地址
     */
    String buildEndpoint(AiCustomProperties props);

    /**
     * 构建嵌入请求头
     *
     * @param props 配置属性
     * @return 请求头 Map
     */
    Map<String, String> buildHeaders(AiCustomProperties props);

    /**
     * 构建嵌入请求体
     *
     * @param inputs 待向量化的文本列表
     * @param props  配置属性
     * @return 请求体键值对
     */
    Map<String, Object> buildRequestBody(List<String> inputs, AiCustomProperties props);

    /**
     * 解析嵌入响应为向量列表（顺序与输入文本一致）
     *
     * @param responseBody 原始响应 JSON
     * @return 向量列表
     */
    List<float[]> parseEmbeddings(String responseBody);
}
