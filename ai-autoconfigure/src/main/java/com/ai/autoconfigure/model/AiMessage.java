package com.ai.autoconfigure.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * AI 消息实体
 * <p>
 * 表示一条对话消息，包含角色和内容。
 * <br>function calling 场景下：
 * <ul>
 *     <li>role={@code assistant} 的消息可能携带 {@link #toolCalls}（模型请求调用的工具列表）</li>
 *     <li>role={@code tool} 的消息携带 {@link #toolCallId} 标识是对哪次 tool_call 的响应</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiMessage {

    /** 消息角色: user / system / assistant / tool */
    private String role;

    /** 消息内容 */
    private String content;

    /**
     * 工具调用 ID（role=tool 时必填，用于关联 assistant 消息中的某次 tool_call）
     */
    private String toolCallId;

    /**
     * 模型请求调用的工具列表（role=assistant 时可选，function calling 场景）
     */
    private List<ToolCall> toolCalls;

    /**
     * 思考/推理过程内容（DeepSeek reasoning_content / Ollama thinking 等场景）
     * <p>persistHistory 时保存，后续请求回传时由适配器 toMessageJson 序列化为 reasoning_content。</p>
     */
    private String reasoningContent;

    public AiMessage() {
    }

    public AiMessage(String role, String content) {
        this.role = role;
        this.content = content;
    }

    /**
     * 创建用户消息
     */
    public static AiMessage user(String content) {
        return new AiMessage(MessageRole.USER.getValue(), content);
    }

    /**
     * 创建系统消息
     */
    public static AiMessage system(String content) {
        return new AiMessage(MessageRole.SYSTEM.getValue(), content);
    }

    /**
     * 创建助手消息
     */
    public static AiMessage assistant(String content) {
        return new AiMessage(MessageRole.ASSISTANT.getValue(), content);
    }

    /**
     * 创建带推理过程的助手消息（DeepSeek/Qwen 思考模式场景）
     *
     * @param content         最终回复文本
     * @param reasoningContent 推理过程内容（reasoning_content / thinking）
     */
    public static AiMessage assistant(String content, String reasoningContent) {
        AiMessage msg = new AiMessage(MessageRole.ASSISTANT.getValue(), content);
        msg.setReasoningContent(reasoningContent);
        return msg;
    }

    /**
     * 创建工具调用结果消息（role=tool）
     *
     * @param toolCallId 工具调用 ID（与 assistant 消息中的 tool_calls[i].id 对应）
     * @param content    工具执行结果文本
     */
    public static AiMessage tool(String toolCallId, String content) {
        AiMessage msg = new AiMessage("tool", content);
        msg.setToolCallId(toolCallId);
        return msg;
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

    public String getToolCallId() {
        return toolCallId;
    }

    public void setToolCallId(String toolCallId) {
        this.toolCallId = toolCallId;
    }

    public List<ToolCall> getToolCalls() {
        return toolCalls;
    }

    public void setToolCalls(List<ToolCall> toolCalls) {
        this.toolCalls = toolCalls;
    }

    public String getReasoningContent() {
        return reasoningContent;
    }

    public void setReasoningContent(String reasoningContent) {
        this.reasoningContent = reasoningContent;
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

    /**
     * 模型请求的单次工具调用（对应 OpenAI API tool_calls 数组中的一个元素）
     */
    public static class ToolCall {
        /** 工具调用唯一 ID（tool 消息需引用此 ID） */
        private String id;
        /** 工具函数名 */
        private String name;
        /** 工具参数 JSON 字符串 */
        private String arguments;

        public ToolCall() {
        }

        public ToolCall(String id, String name, String arguments) {
            this.id = id;
            this.name = name;
            this.arguments = arguments;
        }

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getArguments() {
            return arguments;
        }

        public void setArguments(String arguments) {
            this.arguments = arguments;
        }

        @Override
        public String toString() {
            return "ToolCall{id='" + id + "', name='" + name + "', arguments='" + arguments + "'}";
        }
    }
}
