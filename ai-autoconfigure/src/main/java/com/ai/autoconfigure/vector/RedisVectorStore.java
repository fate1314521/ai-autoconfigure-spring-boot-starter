package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.VectorStoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于 Redis 的向量存储实现
 * <p>
 * 使用 StringRedisTemplate（Spring Data Redis），存储格式：
 * <ul>
 *     <li>{keyPrefix}ids：Redis Set，存储全部文档 ID</li>
 *     <li>{keyPrefix}doc:{id}：String，JSON 序列化的 VectorDocument（id/content/metadata/vector）</li>
 * </ul>
 * 相似度查询在 Java 层计算（Redis 原生无向量运算），适用于中小型数据集（万级以内）。
 * 超大规模数据集建议使用 PGVector / Milvus 等专用向量数据库。
 * </p>
 * <p>前置条件：classpath 存在 spring-boot-starter-data-redis 且 Redis 可连接。</p>
 *
 * @author ai-autoconfigure
 */
public class RedisVectorStore implements AiVectorStore {

    private static final Logger log = LoggerFactory.getLogger(RedisVectorStore.class);

    private final StringRedisTemplate redisTemplate;
    private final VectorStoreProperties properties;
    private final ObjectMapper objectMapper;

    public RedisVectorStore(StringRedisTemplate redisTemplate, VectorStoreProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
        this.objectMapper = new ObjectMapper();
    }

    private String getIdsKey() {
        return properties.getRedisKeyPrefix() + "ids";
    }

    private String getDocKey(String id) {
        return properties.getRedisKeyPrefix() + "doc:" + id;
    }

    @Override
    public void add(VectorDocument document) {
        try {
            redisTemplate.opsForValue().set(
                    getDocKey(document.getId()),
                    objectMapper.writeValueAsString(document));
            redisTemplate.opsForSet().add(getIdsKey(), document.getId());
        } catch (Exception e) {
            log.error("[AI-VECTOR-REDIS] add 失败: id={}, error={}", document.getId(), e.getMessage());
            throw new RuntimeException("RedisVectorStore add 失败", e);
        }
    }

    @Override
    public void add(List<VectorDocument> documents) {
        for (VectorDocument doc : documents) {
            add(doc);
        }
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK) {
        return search(queryEmbedding, topK, null);
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK, Map<String, Object> filter) {
        // 从 Redis 加载全部文档，Java 层计算相似度
        Set<String> ids = redisTemplate.opsForSet().members(getIdsKey());
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }

        List<ScoredDoc> scored = new ArrayList<>();
        for (String id : ids) {
            String json = redisTemplate.opsForValue().get(getDocKey(id));
            if (json == null) {
                continue;
            }
            try {
                VectorDocument doc = objectMapper.readValue(json, VectorDocument.class);
                // 元数据过滤
                if (filter != null && !filter.isEmpty() && !matchFilter(doc.getMetadata(), filter)) {
                    continue;
                }
                float score = score(queryEmbedding, doc.getEmbedding());
                scored.add(new ScoredDoc(doc, score));
            } catch (Exception e) {
                log.warn("[AI-VECTOR-REDIS] search 跳过文档 id={}: {}", id, e.getMessage());
            }
        }

        // 降序排列，取 topK
        scored.sort((a, b) -> Float.compare(b.score, a.score));
        List<VectorDocument> result = new ArrayList<>();
        int count = Math.min(topK, scored.size());
        for (int i = 0; i < count; i++) {
            VectorDocument doc = scored.get(i).doc;
            // 回填相似度得分：RAG 的 min-score 过滤与 MMR 重排依赖此字段
            doc.setSimilarityScore(scored.get(i).score);
            result.add(doc);
        }
        return result;
    }

    @Override
    public boolean deleteById(String id) {
        Long removed = redisTemplate.opsForSet().remove(getIdsKey(), id);
        redisTemplate.delete(getDocKey(id));
        return removed != null && removed > 0;
    }

    @Override
    public int deleteByIds(List<String> ids) {
        int count = 0;
        for (String id : ids) {
            if (deleteById(id)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public int deleteByDocIdPrefix(String docIdPrefix) {
        if (!StringUtils.hasText(docIdPrefix)) {
            return 0;
        }
        String prefix = properties.getRedisKeyPrefix() + "doc:" + docIdPrefix;
        Set<String> allIds = redisTemplate.opsForSet().members(getIdsKey());
        if (allIds == null || allIds.isEmpty()) {
            return 0;
        }
        int count = 0;
        List<String> toDelete = new ArrayList<>();
        for (String id : allIds) {
            if (id.startsWith(docIdPrefix)) {
                toDelete.add(id);
            }
        }
        for (String id : toDelete) {
            redisTemplate.opsForSet().remove(getIdsKey(), id);
            redisTemplate.delete(getDocKey(id));
            count++;
        }
        return count;
    }

    @Override
    public int size() {
        Set<String> ids = redisTemplate.opsForSet().members(getIdsKey());
        return ids != null ? ids.size() : 0;
    }

    @Override
    public void clear() {
        // 删除所有 doc key + ids set
        Set<String> ids = redisTemplate.opsForSet().members(getIdsKey());
        if (ids != null) {
            for (String id : ids) {
                redisTemplate.delete(getDocKey(id));
            }
        }
        redisTemplate.delete(getIdsKey());
        log.info("[AI-VECTOR-REDIS] 已清空全部向量数据");
    }

    // ==================== 工具方法 ====================

    /**
     * 元数据过滤（全部键值对匹配）
     * <p>语义说明：当文档元数据为空但 filter 非空时返回 false（排除该文档）。
     * 这是合理的默认行为：若业务要求按元数据字段过滤，没有该字段的文档不应出现在结果中。</p>
     */
    private boolean matchFilter(Map<String, Object> metadata, Map<String, Object> filter) {
        // null 或空 filter 表示不过滤，直接放行
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        if (metadata == null || metadata.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, Object> entry : filter.entrySet()) {
            Object actual = metadata.get(entry.getKey());
            if (actual == null || !actual.toString().equals(entry.getValue().toString())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 按 {@code vector-store.similarity} 配置计算相似度（统一为「越大越相似」）：
     * cosine → 余弦；l2 → {@code 1/(1+欧氏距离)}；dot → 内积。
     * 与其他向量库实现保持一致，避免 min-score 过滤语义因存储实现不同而漂移。
     */
    private float score(float[] query, float[] target) {
        if (target == null || query.length != target.length) {
            return 0f;
        }
        String similarity = properties.getSimilarity();
        if ("l2".equalsIgnoreCase(similarity)) {
            double sum = 0.0D;
            for (int i = 0; i < query.length; i++) {
                double diff = query[i] - target[i];
                sum += diff * diff;
            }
            return (float) (1.0D / (1.0D + Math.sqrt(sum)));
        }
        if ("dot".equalsIgnoreCase(similarity)) {
            double dot = 0.0D;
            for (int i = 0; i < query.length; i++) {
                dot += (double) query[i] * target[i];
            }
            return (float) dot;
        }
        return cosineSimilarity(query, target);
    }

    /** 余弦相似度（0~1 越高越相似） */
    private float cosineSimilarity(float[] a, float[] b) {
        if (a.length != b.length) {
            return 0f;
        }
        float dot = 0f, normA = 0f, normB = 0f;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0f || normB == 0f) {
            return 0f;
        }
        return dot / (float) (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static class ScoredDoc {
        final VectorDocument doc;
        final float score;
        ScoredDoc(VectorDocument doc, float score) {
            this.doc = doc;
            this.score = score;
        }
    }
}
