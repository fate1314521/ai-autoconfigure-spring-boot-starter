package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.vector.VectorDocument;

import java.util.ArrayList;
import java.util.List;

/**
 * RAG 问答结果
 * <p>
 * 同时返回模型答案与命中的参考资料，便于业务方做引用展示、来源审计与权限核对。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class RagResult {

    /** 模型生成的答案 */
    private String answer;

    /** 命中的参考资料（重排后顺序，已回填 similarityScore / rerankScore） */
    private List<VectorDocument> sources = new ArrayList<>();

    public RagResult() {
    }

    public RagResult(String answer, List<VectorDocument> sources) {
        this.answer = answer;
        if (sources != null) {
            this.sources = sources;
        }
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public List<VectorDocument> getSources() {
        return sources;
    }

    public void setSources(List<VectorDocument> sources) {
        this.sources = sources != null ? sources : new ArrayList<>();
    }

    @Override
    public String toString() {
        return "RagResult{answerLength=" + (answer != null ? answer.length() : 0)
                + ", sources=" + sources.size() + "}";
    }
}
