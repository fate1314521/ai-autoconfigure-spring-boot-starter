package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.RagProperties;
import com.ai.autoconfigure.vector.VectorDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 外部 HTTP 重排实现
 * <p>
 * 请求/响应格式兼容 Cohere Rerank、Jina Reranker、DashScope gte-rerank 等主流服务：
 * <pre>
 * 请求: {"model": "...", "query": "...", "documents": ["...", "..."], "top_n": N}
 * 响应: {"results": [{"index": 0, "relevance_score": 0.98}, ...]}
 *       DashScope 为 {"output": {"results": [...]}}，同样支持
 * </pre>
 * 复用自动配置共享的 {@link CloseableHttpClient}（连接池、代理、空闲驱逐统一管理），
 * 鉴权头名称与前缀取全局配置，避免硬编码。重排服务不可用时降级为向量相似度顺序，
 * 不阻断 RAG 主链路。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class HttpReranker implements Reranker {

    private static final Logger log = LoggerFactory.getLogger(HttpReranker.class);

    private final CloseableHttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final RagProperties.Rerank rerank;
    private final String authHeader;
    private final String authValuePrefix;
    private final String globalApiKey;

    public HttpReranker(CloseableHttpClient httpClient, ObjectMapper objectMapper,
                        AiCustomProperties properties) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.rerank = properties.getRag().getRerank();
        this.authHeader = properties.getAuthHeader();
        this.authValuePrefix = properties.getAuthValuePrefix();
        this.globalApiKey = properties.getApiKey();
    }

    @Override
    public String getType() {
        return "http";
    }

    @Override
    public List<VectorDocument> rerank(String query, List<VectorDocument> candidates, int topN) {
        if (candidates == null || candidates.isEmpty() || topN <= 0) {
            return new ArrayList<>();
        }
        try {
            List<VectorDocument> reranked = doRerank(query, candidates, topN);
            if (!reranked.isEmpty()) {
                return reranked;
            }
            log.warn("[AI-RAG] 重排服务返回空结果，回退向量相似度顺序");
        } catch (Exception e) {
            // 重排属增强环节，失败不得中断检索主链路
            log.warn("[AI-RAG] 重排服务调用失败，回退向量相似度顺序: {}", e.getMessage());
        }
        return fallback(candidates, topN);
    }

    private List<VectorDocument> doRerank(String query, List<VectorDocument> candidates, int topN) throws Exception {
        HttpPost httpPost = new HttpPost(buildEndpoint());
        httpPost.setHeader("Content-Type", "application/json");
        applyAuth(httpPost);

        List<String> documents = new ArrayList<>(candidates.size());
        for (VectorDocument candidate : candidates) {
            documents.add(candidate.getContent() != null ? candidate.getContent() : "");
        }
        Map<String, Object> body = new HashMap<>();
        body.put("model", rerank.getModel());
        body.put("query", query);
        body.put("documents", documents);
        body.put("top_n", topN);

        httpPost.setEntity(new StringEntity(objectMapper.writeValueAsString(body), ContentType.APPLICATION_JSON));
        int timeoutMs = rerank.getTimeout() > 0 ? rerank.getTimeout() : 5000;
        Timeout timeout = Timeout.ofMilliseconds(timeoutMs);
        httpPost.setConfig(RequestConfig.custom()
                .setConnectTimeout(timeout)
                .setResponseTimeout(timeout)
                .setConnectionRequestTimeout(timeout)
                .build());

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            String responseBody = EntityUtils.toString(response.getEntity(), StandardCharsets.UTF_8);
            int status = response.getCode();
            if (status < 200 || status >= 300) {
                throw new IllegalStateException("HTTP " + status + ": " + abbreviate(responseBody));
            }
            return parseResults(responseBody, candidates, topN);
        }
    }

    private void applyAuth(HttpPost httpPost) {
        String apiKey = (rerank.getApiKey() != null && !rerank.getApiKey().isEmpty())
                ? rerank.getApiKey()
                : globalApiKey;
        if (apiKey != null && !apiKey.isEmpty()) {
            String prefix = authValuePrefix != null ? authValuePrefix : "";
            httpPost.setHeader(authHeader != null ? authHeader : "Authorization", prefix + apiKey);
        }
    }

    /**
     * 解析重排结果：兼容 results / data / output.results 三种主流结构
     */
    private List<VectorDocument> parseResults(String responseBody, List<VectorDocument> candidates, int topN)
            throws Exception {
        JsonNode root = objectMapper.readTree(responseBody);
        JsonNode results = root.path("results");
        if (!results.isArray() || results.size() == 0) {
            results = root.path("data");
        }
        if (!results.isArray() || results.size() == 0) {
            results = root.path("output").path("results");
        }
        if (!results.isArray() || results.size() == 0) {
            return new ArrayList<>();
        }
        List<ScoredIndex> scored = new ArrayList<>();
        for (JsonNode item : results) {
            int index = item.path("index").asInt(-1);
            double score = item.path("relevance_score").asDouble(Double.NaN);
            if (Double.isNaN(score)) {
                score = item.path("score").asDouble(Double.NaN);
            }
            if (index >= 0 && index < candidates.size() && !Double.isNaN(score)) {
                scored.add(new ScoredIndex(index, score));
            }
        }
        scored.sort((a, b) -> Double.compare(b.score, a.score));
        List<VectorDocument> reranked = new ArrayList<>();
        for (ScoredIndex item : scored) {
            if (reranked.size() >= topN) {
                break;
            }
            VectorDocument document = candidates.get(item.index);
            document.setRerankScore(item.score);
            reranked.add(document);
        }
        return reranked;
    }

    private String buildEndpoint() {
        String baseUrl = rerank.getBaseUrl();
        if (baseUrl == null) {
            throw new IllegalStateException("[spring.ai.custom.rag.rerank] base-url 不能为空");
        }
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String path = rerank.getPath();
        if (path == null || path.isEmpty()) {
            path = "/rerank";
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return base + path;
    }

    private List<VectorDocument> fallback(List<VectorDocument> candidates, int topN) {
        List<VectorDocument> result = new ArrayList<>();
        for (VectorDocument candidate : candidates) {
            if (result.size() >= topN) {
                break;
            }
            result.add(candidate);
        }
        return result;
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 200 ? text.substring(0, 200) + "..." : text;
    }

    /** 重排结果条目 */
    private static class ScoredIndex {
        private final int index;
        private final double score;

        ScoredIndex(int index, double score) {
            this.index = index;
            this.score = score;
        }
    }
}
