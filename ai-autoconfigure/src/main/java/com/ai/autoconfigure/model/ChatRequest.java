package com.ai.autoconfigure.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 聊天请求实体
 * <p>
 * 支持多轮对话，可携带历史消息、角色、自定义参数。
 * 业务方可通过 {@link #sessionId} 区分不同用户会话。
 * </p>
 *
 * @author ai-autoconfigure
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatRequest {

    /** 当前用户输入 */
    private String prompt;

    /** 对话历史（多轮对话上下文） */
    private List<AiMessage> history = new ArrayList<>();

    /** 系统指令（角色设定、行为约束等） */
    private String systemPrompt;

    /** 会话 ID，用于隔离不同用户的对话上下文 */
    private String sessionId;

    /** 覆盖默认模型名称（可选） */
    private String modelName;

    /** 覆盖默认 maxTokens（可选） */
    private Integer maxTokens;

    /** 覆盖默认 temperature（可选） */
    private Double temperature;

    /** 是否启用流式响应（覆盖全局配置） */
    private Boolean stream;

    /** 是否启用思考模式（覆盖全局 thinking.enable，null 表示使用全局配置） */
    private Boolean thinking;

    /** 自定义参数，透传到请求体顶层（覆盖全局 custom-params 中的同名键） */
    private Map<String, Object> extraParams;

    /** 扩展参数（透传给模型API的额外字段） */
    private List<AiMessage> messages;

    /** 断点续传的最后事件 ID（SSE Last-Event-ID），非空时服务端尝试从该事件之后继续推送 */
    private String lastEventId;

    /**
     * 本次请求附带的工具定义（function calling 场景）。
     * 若为 null 或空列表，模型不会返回工具调用。
     * <p>业务方可直接设置此列表，或使用 AiAgentExecutor 自动注入注册表全部工具。</p>
     */
    private List<ToolDefinition> tools;

    public ChatRequest() {
    }

    /**
     * 快捷构造：单轮对话
     *
     * @param prompt 用户输入
     */
    public ChatRequest(String prompt) {
        this.prompt = prompt;
    }

    /**
     * 添加一条历史消息
     *
     * @param message 消息
     * @return this（支持链式调用）
     */
    public ChatRequest addHistory(AiMessage message) {
        this.history.add(message);
        return this;
    }

    /**
     * 添加用户历史消息
     */
    public ChatRequest addUserHistory(String content) {
        this.history.add(AiMessage.user(content));
        return this;
    }

    /**
     * 添加助手历史消息
     */
    public ChatRequest addAssistantHistory(String content) {
        this.history.add(AiMessage.assistant(content));
        return this;
    }

    public String getPrompt() {
        return prompt;
    }

    public void setPrompt(String prompt) {
        this.prompt = prompt;
    }

    public List<AiMessage> getHistory() {
        return history;
    }

    public void setHistory(List<AiMessage> history) {
        this.history = history;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public void setSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public Integer getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(Integer maxTokens) {
        this.maxTokens = maxTokens;
    }

    public Double getTemperature() {
        return temperature;
    }

    public void setTemperature(Double temperature) {
        this.temperature = temperature;
    }

    public Boolean getStream() {
        return stream;
    }

    public void setStream(Boolean stream) {
        this.stream = stream;
    }

    public Boolean getThinking() {
        return thinking;
    }

    public void setThinking(Boolean thinking) {
        this.thinking = thinking;
    }

    public Map<String, Object> getExtraParams() {
        return extraParams;
    }

    public void setExtraParams(Map<String, Object> extraParams) {
        this.extraParams = extraParams;
    }

    public List<AiMessage> getMessages() {
        return messages;
    }

    public void setMessages(List<AiMessage> messages) {
        this.messages = messages;
    }

    public String getLastEventId() {
        return lastEventId;
    }

    public void setLastEventId(String lastEventId) {
        this.lastEventId = lastEventId;
    }

    public List<ToolDefinition> getTools() {
        return tools;
    }

    public void setTools(List<ToolDefinition> tools) {
        this.tools = tools;
    }

    @Override
    public String toString() {
        return "ChatRequest{prompt='" + prompt + "', sessionId='" + sessionId + "', historySize=" + history.size() + "}";
    }

    /**
     * 工具定义（传给模型 API 的 tools 数组元素，遵循 OpenAI 格式）
     * <pre>
     * {
     *   "type": "function",
     *   "function": {
     *     "name": "get_weather",
     *     "description": "获取指定城市的天气",
     *     "parameters": { "type": "object", "properties": {...} }
     *   }
     * }
     * </pre>
     */
    public static class ToolDefinition {
        /** 固定值 "function"（预留 type 字段，兼容未来支持的其它工具类型） */
        private String type = "function";
        /** 函数名（模型调用时以此名标识，需与 AiTool.getName() 对应） */
        private String name;
        /** 函数描述（模型据此决定何时调用此工具） */
        private String description;
        /** 参数 JSON Schema 对象（OpenAI API 直接透传，建议用 Map 或 Jackson ObjectNode 构建） */
        private Object parameters;

        public ToolDefinition() {
        }

        public ToolDefinition(String name, String description, Object parameters) {
            this.name = name;
            this.description = description;
            this.parameters = parameters;
        }

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getDescription() {
            return description;
        }

        public void setDescription(String description) {
            this.description = description;
        }

        public Object getParameters() {
            return parameters;
        }

        public void setParameters(Object parameters) {
            this.parameters = parameters;
        }
    }
}
