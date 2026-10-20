package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.AiCustomProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * OpenAI 兼容嵌入适配器
 * <p>
 * 端点: POST {base-url}/embeddings
 * 兼容 OpenAI 官方、DashScope 兼容模式（qwen text-embedding 系列）等。
 * 请求体: {"model": "...", "input": [...]}
 * </p>
 *
 * @author ai-autoconfigure
 */
public class OpenAiEmbeddingAdapter implements AiEmbeddingAdapter {

    protected final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String getProviderName() {
        return "openai";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        // 嵌入服务地址优先使用 embedding 专属配置，未配置时回退全局配置
        String base = resolveBaseUrl(props);
        if (base == null || base.isEmpty()) {
            throw new IllegalStateException(
                    "[spring.ai.custom] embedding.base-url 或全局 base-url 不能为空（嵌入服务地址未配置）");
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/embeddings";
    }

    @Override
    public Map<String, String> buildHeaders(AiCustomProperties props) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        String apiKey = resolveApiKey(props);
        if (apiKey != null && !apiKey.isEmpty()) {
            String header = props.getAuthHeader() != null ? props.getAuthHeader() : "Authorization";
            String prefix = props.getAuthValuePrefix() != null ? props.getAuthValuePrefix() : "Bearer ";
            headers.put(header, prefix + apiKey);
        }
        return headers;
    }

    @Override
    public Map<String, Object> buildRequestBody(List<String> inputs, AiCustomProperties props) {
        Map<String, Object> body = new HashMap<>();
        body.put("model", props.getEmbedding().getModelName());
        body.put("input", inputs);
        return body;
    }

    @Override
    public List<float[]> parseEmbeddings(String responseBody) {
        List<float[]> result = new ArrayList<>();
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode data = root.path("data");
            if (data.isArray()) {
                // 防御性排序: OpenAI 协议 data[].index 标识输入顺序，
                // 部分兼容服务可能乱序返回，按 index 重排避免文档与向量错配；
                // 无 index 字段时保持响应原始顺序
                Map<Integer, float[]> indexed = new TreeMap<>();
                boolean allIndexed = data.size() > 0;
                for (JsonNode item : data) {
                    JsonNode index = item.path("index");
                    float[] embedding = toFloatArray(item.path("embedding"));
                    if (index.isNumber()) {
                        indexed.put(index.asInt(), embedding);
                    } else {
                        allIndexed = false;
                        result.add(embedding);
                    }
                }
                if (allIndexed) {
                    result.addAll(indexed.values());
                }
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("解析嵌入响应失败: " + e.getMessage(), e);
        }
        return result;
    }

    protected String resolveBaseUrl(AiCustomProperties props) {
        if (props.getEmbedding() != null && props.getEmbedding().getBaseUrl() != null
                && !props.getEmbedding().getBaseUrl().isEmpty()) {
            return props.getEmbedding().getBaseUrl();
        }
        return props.getBaseUrl();
    }

    protected String resolveApiKey(AiCustomProperties props) {
        if (props.getEmbedding() != null && props.getEmbedding().getApiKey() != null
                && !props.getEmbedding().getApiKey().isEmpty()) {
            return props.getEmbedding().getApiKey();
        }
        return props.getApiKey();
    }

    private float[] toFloatArray(JsonNode arrayNode) {
        if (!arrayNode.isArray()) {
            return new float[0];
        }
        float[] vector = new float[arrayNode.size()];
        for (int i = 0; i < arrayNode.size(); i++) {
            vector[i] = (float) arrayNode.get(i).asDouble();
        }
        return vector;
    }
}
