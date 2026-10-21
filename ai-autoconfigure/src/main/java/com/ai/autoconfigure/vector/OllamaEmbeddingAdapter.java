package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.AiCustomProperties;

import java.util.List;
import java.util.Map;

/**
 * Ollama 嵌入适配器
 * <p>
 * 端点: POST {base-url}/api/embed
 * 请求体: {"model": "...", "input": [...]}
 * 响应体: {"embeddings": [[...], ...]}
 * </p>
 *
 * @author ai-autoconfigure
 */
public class OllamaEmbeddingAdapter extends OpenAiEmbeddingAdapter {

    @Override
    public String getProviderName() {
        return "ollama";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        // Ollama 嵌入端点: POST {base-url}/api/embed
        // base-url 优先 embedding 专属配置，未配置时回退全局 base-url，再回退默认 localhost:11434
        String base = resolveBaseUrl(props);
        if (base == null || base.isEmpty()) {
            base = "http://localhost:11434";
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/embed";
    }

    @Override
    public Map<String, String> buildHeaders(AiCustomProperties props) {
        // Ollama 本地服务无需鉴权
        Map<String, String> headers = new java.util.HashMap<>();
        headers.put("Content-Type", "application/json");
        return headers;
    }

    @Override
    public List<float[]> parseEmbeddings(String responseBody) {
        List<float[]> result = new java.util.ArrayList<>();
        try {
            com.fasterxml.jackson.databind.JsonNode root = objectMapper.readTree(responseBody);
            com.fasterxml.jackson.databind.JsonNode embeddings = root.path("embeddings");
            if (embeddings.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode vector : embeddings) {
                    float[] arr = new float[vector.size()];
                    for (int i = 0; i < vector.size(); i++) {
                        arr[i] = (float) vector.get(i).asDouble();
                    }
                    result.add(arr);
                }
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("解析 Ollama 嵌入响应失败: " + e.getMessage(), e);
        }
        return result;
    }
}
