package com.ai.autoconfigure.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 聊天响应实体
 * <p>
 * 封装模型返回的完整结果，包含文本内容、token消耗等信息。
 * </p>
 *
 * @author ai-autoconfigure
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatResponse {

    /** 模型返回的完整文本 */
    private String content;

    /** 思考过程（推理模型的 reasoning_content / thinking 字段，未启用思考模式时为 null） */
    private String reasoningContent;

    /** 模型名称 */
    private String model;

    /** 会话/请求ID（用于追踪） */
    private String id;

    /** 输入 token 消耗 */
    private Integer promptTokens;

    /** 输出 token 消耗 */
    private Integer completionTokens;

    /** 总 token 消耗 */
    private Integer totalTokens;

    /** 响应耗时（毫秒） */
    private Long elapsedMillis;

    /** 原始响应 JSON（调试用） */
    private String rawResponse;

    public ChatResponse() {
    }

    public ChatResponse(String content) {
        this.content = content;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getReasoningContent() {
        return reasoningContent;
    }

    public void setReasoningContent(String reasoningContent) {
        this.reasoningContent = reasoningContent;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public void setPromptTokens(Integer promptTokens) {
        this.promptTokens = promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public void setCompletionTokens(Integer completionTokens) {
        this.completionTokens = completionTokens;
    }

    public Integer getTotalTokens() {
        return totalTokens;
    }

    public void setTotalTokens(Integer totalTokens) {
        this.totalTokens = totalTokens;
    }

    public Long getElapsedMillis() {
        return elapsedMillis;
    }

    public void setElapsedMillis(Long elapsedMillis) {
        this.elapsedMillis = elapsedMillis;
    }

    public String getRawResponse() {
        return rawResponse;
    }

    public void setRawResponse(String rawResponse) {
        this.rawResponse = rawResponse;
    }

    @Override
    public String toString() {
        return "ChatResponse{model='" + model + "', content='" + (content != null && content.length() > 50 ? content.substring(0, 50) + "..." : content) + "', totalTokens=" + totalTokens + "}";
    }
}
