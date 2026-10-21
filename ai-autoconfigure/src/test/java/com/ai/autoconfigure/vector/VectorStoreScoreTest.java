package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.VectorStoreProperties;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 外部向量库检索得分回填测试
 * <p>
 * RAG 的 min-score 过滤与 MMR 重排依赖 {@link VectorDocument#getSimilarityScore()}，
 * 若外部实现（Redis / pgvector / Milvus）检索结果未回填得分，会静默丢弃全部结果，
 * 因此此处针对每个实现的得分换算/回填逻辑做回归测试。
 * </p>
 *
 * @author ai-autoconfigure
 */
class VectorStoreScoreTest {

    // ==================== pgvector 距离 → 相似度 ====================

    @Test
    void pgVector_similarityConversions() {
        PgVectorStore cosine = pgStore("cosine");
        assertThat(cosine.distanceOperator()).isEqualTo("<=>");
        assertThat(cosine.toSimilarity(0.0D)).isEqualTo(1.0D);
        assertThat(cosine.toSimilarity(1.0D)).isEqualTo(0.0D);

        PgVectorStore dot = pgStore("dot");
        assertThat(dot.distanceOperator()).isEqualTo("<#>");
        assertThat(dot.toSimilarity(-0.8D)).isEqualTo(0.8D);

        PgVectorStore l2 = pgStore("l2");
        assertThat(l2.distanceOperator()).isEqualTo("<->");
        assertThat(l2.toSimilarity(0.0D)).isEqualTo(1.0D);
        assertThat(l2.toSimilarity(3.0D)).isEqualTo(0.25D);
    }

    @Test
    void pgVector_invalidIdentifier_shouldFailFast() {
        VectorStoreProperties properties = new VectorStoreProperties();
        properties.setPgTable("doc; DROP TABLE users");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new PgVectorStore(mock(javax.sql.DataSource.class), properties))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pg-table");
    }

    // ==================== Redis 检索得分回填 ====================

    @Test
    @SuppressWarnings("unchecked")
    void redisVectorStore_shouldPopulateSimilarityScore() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        VectorStoreProperties properties = new VectorStoreProperties();
        String idsKey = properties.getRedisKeyPrefix() + "ids";

        VectorDocument matched = new VectorDocument("doc-a", "苹果富含维生素C",
                new float[]{1.0F, 0.0F});
        VectorDocument other = new VectorDocument("doc-b", "香蕉富含钾元素",
                new float[]{0.0F, 1.0F});

        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        when(setOps.members(idsKey)).thenReturn(new HashSet<>(Arrays.asList("doc-a", "doc-b")));
        when(valueOps.get(properties.getRedisKeyPrefix() + "doc:doc-a"))
                .thenReturn(mapper.writeValueAsString(matched));
        when(valueOps.get(properties.getRedisKeyPrefix() + "doc:doc-b"))
                .thenReturn(mapper.writeValueAsString(other));

        RedisVectorStore store = new RedisVectorStore(redisTemplate, properties);
        List<VectorDocument> results = store.search(new float[]{1.0F, 0.0F}, 10);

        assertThat(results).hasSize(2);
        assertThat(results.get(0).getId()).isEqualTo("doc-a");
        // 文案顺序相关：完全同向应为 1.0，正交应为 0.0
        assertThat(results.get(0).getSimilarityScore()).isEqualTo(1.0D);
        assertThat(results.get(1).getSimilarityScore()).isEqualTo(0.0D);
    }

    private PgVectorStore pgStore(String similarity) {
        VectorStoreProperties properties = new VectorStoreProperties();
        properties.setSimilarity(similarity);
        return new PgVectorStore(mock(javax.sql.DataSource.class), properties);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisVectorStore_shouldHonorL2SimilarityConfig() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        VectorStoreProperties properties = new VectorStoreProperties();
        properties.setSimilarity("l2");
        String idsKey = properties.getRedisKeyPrefix() + "ids";
        VectorDocument document = new VectorDocument("doc-a", "内容", new float[]{1.0F, 0.0F});
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        when(setOps.members(idsKey)).thenReturn(new HashSet<>(Arrays.asList("doc-a")));
        when(valueOps.get(properties.getRedisKeyPrefix() + "doc:doc-a"))
                .thenReturn(mapper.writeValueAsString(document));

        List<VectorDocument> results = new RedisVectorStore(redisTemplate, properties)
                .search(new float[]{0.0F, 0.0F}, 1);

        // 欧氏距离 = 1，换算为 1/(1+1) = 0.5
        assertThat(results).hasSize(1);
        assertThat(results.get(0).getSimilarityScore()).isEqualTo(0.5D);
    }
}
