package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.vector.VectorDocument;

import java.util.List;

/**
 * 重排扩展点
 * <p>
 * 向量检索只保证「语义相近」，重排负责在召回候选集上做更精细的相关性排序。
 * 内置实现：
 * <ul>
 *     <li>{@link NoOpReranker}：不重排，直接返回向量相似度顺序（默认）</li>
 *     <li>{@link MmrReranker}：MMR 算法，在相关性与多样性之间取平衡，无需外部服务</li>
 *     <li>{@link HttpReranker}：调用外部重排服务（Cohere / Jina / DashScope 等），失败自动回退</li>
 * </ul>
 * 业务方可实现此接口并注册 Bean 覆盖默认实现。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface Reranker {

    /**
     * 重排类型标识
     *
     * @return 类型名，如 none / mmr / http
     */
    String getType();

    /**
     * 对候选文档重排
     *
     * @param query      用户查询原文
     * @param candidates 向量检索召回的候选文档（按相似度降序）
     * @param topN       重排后返回条数
     * @return 重排后的文档列表
     */
    List<VectorDocument> rerank(String query, List<VectorDocument> candidates, int topN);
}
