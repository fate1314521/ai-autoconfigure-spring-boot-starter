package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.tool.AiTool;
import com.ai.autoconfigure.vector.VectorDocument;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * RAG 检索工具（内置 AiTool）
 * <p>
 * 将 {@link RagService#retrieve(String, int, Map)} 封装为 function-calling 工具，
 * 使 Agent 在对话中可自主触发文档检索，将查询结果作为上下文注入后续生成。
 * </p>
 * <p>
 * 参数说明：
 * <ul>
 *     <li>{@code query}（必填）：自然语言查询文本；</li>
 *     <li>{@code top_k}（可选，默认 rag.top-k）：返回片段数；</li>
 *     <li>{@code filter}（可选）：元数据过滤 JSON 对象，如 {@code {"tenantId":"t1"}}。</li>
 * </ul>
 * 返回值：JSON 字符串，字段 {@code hit_count} 为命中数，{@code sources} 为片段列表
 * （含 {@code id}、{@code content}、{@code similarity_score}、{@code metadata}）。
 * </p>
 *
 * @author ai-autoconfigure
 * @see AiTool
 */
public class RagRetrievalTool implements AiTool {

    private static final Logger log = LoggerFactory.getLogger(RagRetrievalTool.class);

    private static final String TOOL_NAME = "rag_retrieve";
    private static final String TOOL_DESC = "在知识库中检索与查询文本最相关的文档片段，返回含得分和元数据的片段列表";

    private final RagService ragService;
    private final ObjectMapper objectMapper;

    public RagRetrievalTool(RagService ragService, ObjectMapper objectMapper) {
        this.ragService = ragService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return TOOL_DESC;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        Map<String, Object> schema = new HashMap<>();
        schema.put("type", "object");

        Map<String, Object> properties = new HashMap<>();
        properties.put("query", buildStringSchema("查询文本，自然语言，用于检索相关知识片段"));
        properties.put("top_k", buildIntegerSchema("返回片段数，<= 0 时使用默认值"));
        properties.put("filter", buildObjectSchema("元数据过滤条件（键值对），null 表示不过滤"));
        schema.put("properties", properties);
        schema.put("required", Arrays.asList("query"));
        return schema;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        String query = extractString(args, "query");
        if (!StringUtils.hasText(query)) {
            return "{\"error\":\"query 不能为空\"}";
        }
        int topK = extractInt(args, "top_k", 0);
        @SuppressWarnings("unchecked")
        Map<String, Object> filter = (Map<String, Object>) args.get("filter");

        List<VectorDocument> sources = ragService.retrieve(query, topK, filter);
        SearchResult result = new SearchResult(sources);
        return objectMapper.writeValueAsString(result);
    }

    private String extractString(Map<String, Object> args, String key) {
        Object v = args.get(key);
        return v != null ? v.toString() : null;
    }

    private int extractInt(Map<String, Object> args, String key, int defaultVal) {
        Object v = args.get(key);
        if (v == null) {
            return defaultVal;
        }
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        try {
            return Integer.parseInt(v.toString());
        } catch (NumberFormatException e) {
            log.warn("[AI-RAG-TOOL] 无法解析 {} 为整数，使用默认值: {}", key, v);
            return defaultVal;
        }
    }

    private Map<String, Object> buildStringSchema(String description) {
        Map<String, Object> schema = new HashMap<>();
        schema.put("type", "string");
        schema.put("description", description);
        return schema;
    }

    private Map<String, Object> buildIntegerSchema(String description) {
        Map<String, Object> schema = new HashMap<>();
        schema.put("type", "integer");
        schema.put("description", description);
        return schema;
    }

    private Map<String, Object> buildObjectSchema(String description) {
        Map<String, Object> schema = new HashMap<>();
        schema.put("type", "object");
        schema.put("description", description);
        schema.put("additionalProperties", true);
        return schema;
    }

    // ==================== 内部数据类 ====================

    /** 检索结果 JSON 结构，避免依赖业务方自行组装 */
    static class SearchResult {
        final int hitCount;
        final List<SourceItem> sources;

        SearchResult(List<VectorDocument> sources) {
            this.hitCount = sources.size();
            this.sources = new ArrayList<>(sources.size());
            for (VectorDocument d : sources) {
                Map<String, Object> meta = d.getMetadata() != null
                        ? new HashMap<>(d.getMetadata())
                        : null;
                this.sources.add(new SourceItem(d.getId(), d.getContent(), d.getSimilarityScore(), meta));
            }
        }

        @JsonProperty("hit_count")
        public int getHitCount() { return hitCount; }
        @JsonProperty("sources")
        public List<SourceItem> getSources() { return sources; }
    }

    static class SourceItem {
        final String id;
        final String content;
        final double similarityScore;
        final Map<String, Object> metadata;

        SourceItem(String id, String content, double similarityScore, Map<String, Object> metadata) {
            this.id = id;
            this.content = content;
            this.similarityScore = similarityScore;
            this.metadata = metadata;
        }

        @JsonProperty("id")
        public String getId() { return id; }
        @JsonProperty("content")
        public String getContent() { return content; }
        @JsonProperty("similarity_score")
        public double getSimilarityScore() { return similarityScore; }
        @JsonProperty("metadata")
        public Map<String, Object> getMetadata() { return metadata; }
    }
}
