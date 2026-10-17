package com.ai.autoconfigure.vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 内存向量存储默认实现
 * <p>
 * 使用余弦相似度进行检索，线程安全（CopyOnWriteArrayList）。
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
        if (queryEmbedding == null || queryEmbedding.length == 0 || topK <= 0) {
            return new ArrayList<>();
        }
        List<VectorDocument> scored = new ArrayList<>(documents.size());
        for (VectorDocument doc : documents) {
            if (doc.getEmbedding() != null && doc.getEmbedding().length == queryEmbedding.length) {
                VectorDocument copy = new VectorDocument(doc.getId(), doc.getContent(), doc.getEmbedding(), doc.getMetadata());
                copy.setSimilarityScore(cosineSimilarity(queryEmbedding, doc.getEmbedding()));
                scored.add(copy);
            }
        }
        scored.sort(Comparator.comparingDouble(VectorDocument::getSimilarityScore).reversed());
        return topK >= scored.size() ? scored : new ArrayList<>(scored.subList(0, topK));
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
