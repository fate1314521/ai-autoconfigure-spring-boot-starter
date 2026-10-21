package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.vector.VectorDocument;

import java.util.ArrayList;
import java.util.List;

/**
 * 空重排实现：保持向量相似度顺序，仅截取前 topN 条（默认实现）。
 *
 * @author ai-autoconfigure
 */
public class NoOpReranker implements Reranker {

    @Override
    public String getType() {
        return "none";
    }

    @Override
    public List<VectorDocument> rerank(String query, List<VectorDocument> candidates, int topN) {
        if (candidates == null || candidates.isEmpty() || topN <= 0) {
            return new ArrayList<>();
        }
        if (candidates.size() <= topN) {
            return new ArrayList<>(candidates);
        }
        return new ArrayList<>(candidates.subList(0, topN));
    }
}
