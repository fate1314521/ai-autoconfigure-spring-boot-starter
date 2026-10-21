package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.vector.VectorDocument;

import java.util.List;
import java.util.Map;

/**
 * RAG 检索增强门面
 * <p>
 * 统一封装「切分 → 向量化 → 检索 → 重排 → 生成」链路：
 * <ul>
 *     <li>{@link #ingest(RagDocument)}：文档切分、批量向量化并写入向量库；</li>
 *     <li>{@link #retrieve(String)}：查询向量化 + 向量检索 + 重排，返回命中片段；</li>
 *     <li>{@link #answer(String)}：在检索结果上拼装受限上下文并调用模型生成答案。</li>
 * </ul>
 * 业务方只需注入此接口，无需自行接向量库、写切分逻辑或维护重排策略。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface RagService {

    /**
     * 摄入单个文档（切分 + 向量化 + 写入）
     *
     * @param document 待摄入文档
     * @return 实际写入的切块数量
     */
    int ingest(RagDocument document);

    /**
     * 批量摄入文档
     *
     * @param documents 待摄入文档列表
     * @return 实际写入的切块总数
     */
    int ingest(List<RagDocument> documents);

    /**
     * 检索（使用默认 top-k，不带元数据过滤）
     *
     * @param query 查询文本
     * @return 命中片段（按最终得分降序）
     */
    List<VectorDocument> retrieve(String query);

    /**
     * 检索
     *
     * @param query  查询文本
     * @param topK   返回条数，<= 0 时使用配置默认值
     * @param filter 元数据过滤条件（如租户/部门权限标签），null 表示不过滤
     * @return 命中片段（按最终得分降序）
     */
    List<VectorDocument> retrieve(String query, int topK, Map<String, Object> filter);

    /**
     * 基于检索结果生成答案（默认 top-k，不带过滤）
     *
     * @param question 用户问题
     * @return 答案与参考资料
     */
    RagResult answer(String question);

    /**
     * 基于检索结果生成答案
     *
     * @param question 用户问题
     * @param topK     参考资料条数，<= 0 时使用配置默认值
     * @param filter   元数据过滤条件，null 表示不过滤
     * @return 答案与参考资料
     */
    RagResult answer(String question, int topK, Map<String, Object> filter);

    /**
     * 向量库当前文档（切块）数量
     *
     * @return 文档数量
     */
    int size();

    /**
     * 清空向量库全部数据
     */
    void clear();

    /**
     * 按文档 ID 删除该文档的所有切块（文档级删除）
     * <p>
     * 内部调用 {@code vectorStore.deleteByDocIdPrefix(docId)}，
     * 原子地删除与给定 docId 相关的所有 {@code {docId}#*} 块。
     * </p>
     *
     * @param docId 文档唯一标识
     * @return 实际删除的块数，0 表示文档不存在
     */
    int deleteById(String docId);
}
