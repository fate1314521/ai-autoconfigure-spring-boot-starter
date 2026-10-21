package com.ai.autoconfigure.vector;

import java.util.List;
import java.util.Map;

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
     * 带元数据过滤的相似度检索
     *
     * @param queryEmbedding 查询向量
     * @param topK           返回条数
     * @param filter         元数据过滤条件（文档 metadata 需包含全部指定键值对），null 表示不过滤
     * @return 相似文档列表
     */
    List<VectorDocument> search(float[] queryEmbedding, int topK, Map<String, Object> filter);

    /**
     * 按文档 ID 删除
     *
     * @param id 文档 ID
     * @return true 表示删除成功，false 表示文档不存在
     */
    boolean deleteById(String id);

    /**
     * 按文档 ID 批量删除
     *
     * @param ids 文档 ID 列表
     * @return 实际删除的文档数
     */
    int deleteByIds(List<String> ids);

    /**
     * 按文档 ID 前缀删除所有相关块（用于文档级删除）
     * <p>
     * 块 ID 约定为 {@code {docId}#{chunkIndex}}，此方法删除所有以给定前缀开头的块。
     * 各实现可优化为单次批量删除（如 SQL LIKE / Redis SCAN + DEL）。
     * </p>
     *
     * @param docIdPrefix 文档 ID 前缀（通常为完整 docId，块 ID 为 {@code docId#0}、{@code docId#1} 等）
     * @return 实际删除的块数
     */
    int deleteByDocIdPrefix(String docIdPrefix);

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
