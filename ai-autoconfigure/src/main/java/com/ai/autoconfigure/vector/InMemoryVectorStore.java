package com.ai.autoconfigure.vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.util.StringUtils;

/**
 * 内存向量存储默认实现
 * <p>
 * 使用余弦相似度进行检索，线程安全（CopyOnWriteArrayList）。
 * 支持元数据过滤、按 ID 删除、批量删除。
 * 适合开发/测试与小数据量场景；生产环境建议实现 {@link AiVectorStore}
 * 对接 Milvus / Pinecone / pgvector 等专业向量数据库。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class InMemoryVectorStore implements AiVectorStore {

    private final List<VectorDocument> documents = new CopyOnWriteArrayList<>();

    @Override
    public void add(VectorDocument document) {
        if (document != null && document.getEmbedding() != null && document.getEmbedding().length > 0) {
            documents.add(document);
        }
    }

    @Override
    public void add(List<VectorDocument> documents) {
        if (documents != null) {
            documents.forEach(this::add);
        }
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK) {
        return search(queryEmbedding, topK, null);
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK, Map<String, Object> filter) {
        if (queryEmbedding == null || queryEmbedding.length == 0 || topK <= 0) {
            return new ArrayList<>();
        }
        List<VectorDocument> scored = new ArrayList<>(documents.size());
        for (VectorDocument doc : documents) {
            if (doc.getEmbedding() != null && doc.getEmbedding().length == queryEmbedding.length) {
                // 元数据过滤：文档 metadata 需包含全部指定键值对
                if (!matchFilter(doc.getMetadata(), filter)) {
                    continue;
                }
                VectorDocument copy = new VectorDocument(doc.getId(), doc.getContent(), doc.getEmbedding(), doc.getMetadata());
                copy.setSimilarityScore(cosineSimilarity(queryEmbedding, doc.getEmbedding()));
                scored.add(copy);
            }
        }
        scored.sort(Comparator.comparingDouble(VectorDocument::getSimilarityScore).reversed());
        return topK >= scored.size() ? scored : new ArrayList<>(scored.subList(0, topK));
    }

    @Override
    public boolean deleteById(String id) {
        if (id == null) {
            return false;
        }
        // CopyOnWriteArrayList 的迭代器不支持 remove()，必须使用集合自身的 remove(Object)
        for (VectorDocument doc : documents) {
            if (id.equals(doc.getId())) {
                return documents.remove(doc);
            }
        }
        return false;
    }

    @Override
    public int deleteByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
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
        int count = 0;
        // CopyOnWriteArrayList 不支持迭代器 remove()，使用集合自身的 remove(Object)
        for (VectorDocument doc : documents) {
            if (doc.getId() != null && doc.getId().startsWith(docIdPrefix)) {
                if (documents.remove(doc)) {
                    count++;
                }
            }
        }
        return count;
    }

    @Override
    public int size() {
        return documents.size();
    }

    @Override
    public void clear() {
        documents.clear();
    }

    /**
     * 元数据过滤匹配：文档 metadata 需包含 filter 中全部键值对
     *
     * @param docMetadata 文档元数据
     * @param filter      过滤条件
     * @return true 表示匹配
     */
    private boolean matchFilter(Map<String, Object> docMetadata, Map<String, Object> filter) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        if (docMetadata == null) {
            return false;
        }
        for (Map.Entry<String, Object> entry : filter.entrySet()) {
            Object docValue = docMetadata.get(entry.getKey());
            if (docValue == null || !docValue.equals(entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 计算两个向量的余弦相似度
     */
    static double cosineSimilarity(float[] a, float[] b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
