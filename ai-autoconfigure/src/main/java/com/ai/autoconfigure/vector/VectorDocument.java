package com.ai.autoconfigure.vector;

import java.util.Map;

/**
 * 向量文档实体
 * <p>
 * 包含文档内容、向量表示与元数据；向量检索结果会回填 similarityScore 字段。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class VectorDocument {

    /** 文档唯一标识 */
    private String id;

    /** 文档原文内容 */
    private String content;

    /** 文档向量 */
    private float[] embedding;

    /** 扩展元数据（如来源、标签等） */
    private Map<String, Object> metadata;

    /** 相似度得分（余弦相似度，检索时回填，范围约 [-1, 1]） */
    private double similarityScore;

    /** 重排得分（外部重排服务返回的相关性分数；未启用重排或重排降级时为 null） */
    private Double rerankScore;

    public VectorDocument() {
    }

    public VectorDocument(String id, String content, float[] embedding) {
        this.id = id;
        this.content = content;
        this.embedding = embedding;
    }

    public VectorDocument(String id, String content, float[] embedding, Map<String, Object> metadata) {
        this.id = id;
        this.content = content;
        this.embedding = embedding;
        this.metadata = metadata;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public float[] getEmbedding() {
        return embedding;
    }

    public void setEmbedding(float[] embedding) {
        this.embedding = embedding;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = metadata;
    }

    public double getSimilarityScore() {
        return similarityScore;
    }

    public void setSimilarityScore(double similarityScore) {
        this.similarityScore = similarityScore;
    }

    public Double getRerankScore() {
        return rerankScore;
    }

    public void setRerankScore(Double rerankScore) {
        this.rerankScore = rerankScore;
    }

    @Override
    public String toString() {
        return "VectorDocument{id='" + id + "', content='"
                + (content != null && content.length() > 30 ? content.substring(0, 30) + "..." : content)
                + "', score=" + similarityScore + "}";
    }
}
