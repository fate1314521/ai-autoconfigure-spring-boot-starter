package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.vector.VectorDocument;

import java.util.ArrayList;
import java.util.List;

/**
 * MMR（Maximal Marginal Relevance）重排实现
 * <p>
 * 每一步在「与查询的相关性」和「与已选结果的冗余度」之间取折中：
 * <pre>score = λ * relevance − (1 − λ) * maxSimilarityToSelected</pre>
 * λ 越大越偏相关性，越小越偏多样性。适用于同一主题存在大量重复片段的场景
 * （如长篇文档的相似段落），可显著减少答案上下文中的重复信息。
 * </p>
 * <p>相关性取向量检索回填的 similarityScore；多样性取候选向量间余弦相似度。
 * 候选缺少向量时退化为按相似度排序，保证功能可用。</p>
 *
 * @author ai-autoconfigure
 */
public class MmrReranker implements Reranker {

    private final double lambda;

    /**
     * @param lambda 相关性权重，取值 [0, 1]，超出范围自动收敛到边界值
     */
    public MmrReranker(double lambda) {
        this.lambda = Math.max(0.0D, Math.min(1.0D, lambda));
    }

    @Override
    public String getType() {
        return "mmr";
    }

    @Override
    public List<VectorDocument> rerank(String query, List<VectorDocument> candidates, int topN) {
        List<VectorDocument> result = new ArrayList<>();
        if (candidates == null || candidates.isEmpty() || topN <= 0) {
            return result;
        }
        List<VectorDocument> remaining = new ArrayList<>(candidates);
        boolean hasEmbeddings = allHaveEmbeddings(candidates);
        while (!remaining.isEmpty() && result.size() < topN) {
            VectorDocument best = null;
            double bestScore = -Double.MAX_VALUE;
            for (VectorDocument candidate : remaining) {
                double relevance = candidate.getSimilarityScore();
                double redundancy = 0.0D;
                if (hasEmbeddings) {
                    for (VectorDocument selected : result) {
                        redundancy = Math.max(redundancy,
                                cosineSimilarity(candidate.getEmbedding(), selected.getEmbedding()));
                    }
                }
                double score = lambda * relevance - (1.0D - lambda) * redundancy;
                if (score > bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
            if (best == null) {
                break;
            }
            remaining.remove(best);
            result.add(best);
        }
        return result;
    }

    private boolean allHaveEmbeddings(List<VectorDocument> documents) {
        for (VectorDocument document : documents) {
            if (document.getEmbedding() == null || document.getEmbedding().length == 0) {
                return false;
            }
        }
        // 所有候选向量维度必须一致
        int dimension = documents.get(0).getEmbedding().length;
        for (VectorDocument document : documents) {
            if (document.getEmbedding().length != dimension) {
                return false;
            }
        }
        return true;
    }

    /**
     * 余弦相似度，任一向量为零向量时返回 0
     */
    private double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) {
            return 0.0D;
        }
        double dot = 0.0D;
        double normA = 0.0D;
        double normB = 0.0D;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA == 0.0D || normB == 0.0D) {
            return 0.0D;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
