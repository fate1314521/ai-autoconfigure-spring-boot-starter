package com.ai.autoconfigure.vector;

import java.util.List;

/**
 * 向量存储扩展点
 * <p>
 * 默认提供内存实现（InMemoryVectorStore，余弦相似度检索），
 * 业务方可实现此接口对接 Milvus / Pinecone / pgvector / Redis 等
 * 向量数据库，注册为 Spring Bean 即可覆盖默认实现。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiVectorStore {

    /**
     * 新增文档
     *
     * @param document 向量文档
     */
    void add(VectorDocument document);

    /**
     * 批量新增文档
     *
     * @param documents 向量文档列表
     */
    void add(List<VectorDocument> documents);

    /**
     * 相似度检索：返回与查询向量最相似的 topK 个文档（按得分降序）
     *
     * @param queryEmbedding 查询向量
     * @param topK           返回条数
     * @return 相似文档列表（similarityScore 已回填）
     */
    List<VectorDocument> search(float[] queryEmbedding, int topK);

    /**
     * 当前存储的文档数量
     *
     * @return 文档数量
     */
    int size();

    /**
     * 清空存储
     */
    void clear();
}
