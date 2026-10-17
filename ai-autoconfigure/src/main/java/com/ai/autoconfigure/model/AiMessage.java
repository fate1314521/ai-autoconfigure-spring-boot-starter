package com.ai.autoconfigure.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Objects;

/**
 * AI 消息实体
 * <p>
 * 表示一条对话消息，包含角色和内容。
 * </p>
 *
 * @author ai-autoconfigure
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiMessage {

    /** 消息角色: user / system / assistant */
    private String role;

    /** 消息内容 */
    private String content;

    public AiMessage() {
    }

    public AiMessage(String role, String content) {
        this.role = role;
        this.content = content;
    }

    /**
     * 创建用户消息
     *
     * @param content 消息内容
     * @return AiMessage
     */
    public static AiMessage user(String content) {
        return new AiMessage(MessageRole.USER.getValue(), content);
    }

    /**
     * 创建系统消息
     *
     * @param content 消息内容
     * @return AiMessage
     */
    public static AiMessage system(String content) {
        return new AiMessage(MessageRole.SYSTEM.getValue(), content);
    }

    /**
     * 创建助手消息
     *
     * @param content 消息内容
     * @return AiMessage
     */
    public static AiMessage assistant(String content) {
        return new AiMessage(MessageRole.ASSISTANT.getValue(), content);
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        AiMessage aiMessage = (AiMessage) o;
        return Objects.equals(role, aiMessage.role) && Objects.equals(content, aiMessage.content);
    }

    @Override
    public int hashCode() {
        return Objects.hash(role, content);
    }

    @Override
    public String toString() {
        return "AiMessage{role='" + role + "', content='" + content + "'}";
    }
}
