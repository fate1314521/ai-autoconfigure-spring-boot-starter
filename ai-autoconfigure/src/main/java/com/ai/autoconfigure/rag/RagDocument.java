package com.ai.autoconfigure.rag;

import java.util.Map;

/**
 * RAG 摄入文档
 * <p>
 * 表示一份待切分、向量化并写入向量库的原始文档。
 * metadata 会复制到该文档切分出的每一个块上，可用于租户隔离、部门权限过滤等场景
 * （检索时通过 {@code filter} 参数按 metadata 键值对过滤）。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class RagDocument {

    /** 文档唯一标识，为空时摄入过程自动生成 UUID */
    private String id;

    /** 文档原文内容 */
    private String content;

    /** 文档元数据（来源、租户、权限标签等），会复制到每个切块 */
    private Map<String, Object> metadata;

    public RagDocument() {
    }

    public RagDocument(String content) {
        this.content = content;
    }

    public RagDocument(String id, String content, Map<String, Object> metadata) {
        this.id = id;
        this.content = content;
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

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    public void setMetadata(Map<String, Object> metadata) {
        this.metadata = metadata;
    }
}
