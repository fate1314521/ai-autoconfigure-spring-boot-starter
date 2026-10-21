package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.model.MessageRole;
import com.ai.autoconfigure.model.StreamToolCallAccumulator;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Ollama 本地模型适配器
 * <p>
 * Ollama 使用独立的 API 协议，端点: {base-url}/api/chat
 * 默认 base-url: http://localhost:11434
 * 无需 API Key，本地部署。
 * </p>
 * <p>结合 Ollama 官方文档：
 * 模型参数（temperature / max-tokens）映射到 {@code options.temperature} / {@code options.num_predict}；
 * 思考模式映射为 {@code think} 参数（支持 true / false / 模型定义的字符串等级）；
 * 健康探测使用 {@code /api/tags}；向量化使用 {@code /api/embed}（input + embeddings）。</p>
 *
 * @author ai-autoconfigure
 */
public class OllamaAdapter implements AiProviderAdapter {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String getProviderName() {
        return "ollama";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        String base = props.getBaseUrl();
        if (base == null || base.isEmpty()) {
            base = "http://localhost:11434";
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/chat";
    }

    @Override
    public Map<String, String> buildHeaders(AiCustomProperties props) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        // Ollama 本地无需鉴权
        return headers;
    }

    @Override
    public Map<String, Object> buildRequestBody(ChatRequest request, AiCustomProperties props) {
        Map<String, Object> body = new HashMap<>();
        String model = request.getModelName() != null ? request.getModelName() : props.getModelName();
        body.put("model", model);

        // 构建 messages 数组（使用 Object map 以支持 tool_calls 等嵌套字段）
        List<Map<String, Object>> messages = new ArrayList<>();
        if (request.getSystemPrompt() != null && !request.getSystemPrompt().isEmpty()) {
            Map<String, Object> sysMsg = new HashMap<>();
            sysMsg.put("role", MessageRole.SYSTEM.getValue());
            sysMsg.put("content", request.getSystemPrompt());
            messages.add(sysMsg);
        }
        for (AiMessage msg : request.getHistory()) {
            messages.add(toMessageJson(msg));
        }
        Map<String, Object> userMsg = new HashMap<>();
        userMsg.put("role", MessageRole.USER.getValue());
        userMsg.put("content", request.getPrompt());
        messages.add(userMsg);

        body.put("messages", messages);

        // Ollama 工具定义（function calling，/api/chat tools 参数，格式与 OpenAI 一致）
        if (request.getTools() != null && !request.getTools().isEmpty()) {
            List<Map<String, Object>> toolsJson = new ArrayList<>();
            for (ChatRequest.ToolDefinition def : request.getTools()) {
                Map<String, Object> toolJson = new HashMap<>();
                toolJson.put("type", def.getType() != null ? def.getType() : "function");
                Map<String, Object> functionJson = new HashMap<>();
                functionJson.put("name", def.getName());
                functionJson.put("description", def.getDescription());
                if (def.getParameters() != null) {
                    functionJson.put("parameters", def.getParameters());
                }
                toolJson.put("function", functionJson);
                toolsJson.add(toolJson);
            }
            body.put("tools", toolsJson);
        }

        // Ollama 使用 stream 字段
        Boolean stream = request.getStream() != null ? request.getStream() : props.getStream().isEnable();
        body.put("stream", stream);

        // Ollama 模型参数通过 options 传递（官方 /api/chat 文档）：
        // temperature → options.temperature，max-tokens → options.num_predict
        Map<String, Object> options = new HashMap<>();
        Double temperature = request.getTemperature() != null ? request.getTemperature() : props.getTemperature();
        Integer maxTokens = request.getMaxTokens() != null ? request.getMaxTokens() : props.getMaxTokens();
        if (temperature != null) {
            options.put("temperature", temperature);
        }
        if (maxTokens != null && maxTokens > 0) {
            options.put("num_predict", maxTokens);
        }
        if (!options.isEmpty()) {
            body.put("options", options);
        }

        return body;
    }

    @Override
    public ChatResponse parseResponse(String responseBody) {
        ChatResponse response = new ChatResponse();
        response.setRawResponse(responseBody);
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            response.setModel(root.path("model").asText(null));
            response.setId(root.path("id").asText(null));

            JsonNode message = root.path("message");
            if (message.has("content")) {
                response.setContent(message.path("content").asText(""));
            }
            // 思考型模型的思考过程（官方 /api/chat 响应 message.thinking 字段）
            if (message.hasNonNull("thinking")) {
                response.setReasoningContent(message.path("thinking").asText());
            }
            // function calling：解析 tool_calls 数组
            JsonNode toolCallsNode = message.path("tool_calls");
            if (toolCallsNode.isArray() && toolCallsNode.size() > 0) {
                List<AiMessage.ToolCall> toolCalls = new ArrayList<>();
                for (JsonNode tc : toolCallsNode) {
                    AiMessage.ToolCall call = new AiMessage.ToolCall();
                    call.setId(tc.path("id").asText(null));
                    JsonNode fn = tc.path("function");
                    call.setName(fn.path("name").asText(null));
                    call.setArguments(fn.path("arguments").asText(""));
                    toolCalls.add(call);
                }
                response.setToolCalls(toolCalls);
            }

            // Ollama 使用 different field names
            JsonNode evalCount = root.path("eval_count");
            JsonNode promptEvalCount = root.path("prompt_eval_count");
            if (!evalCount.isMissingNode()) {
                response.setCompletionTokens(evalCount.asInt(0));
            }
            if (!promptEvalCount.isMissingNode()) {
                response.setPromptTokens(promptEvalCount.asInt(0));
            }
            if (!evalCount.isMissingNode() && !promptEvalCount.isMissingNode()) {
                response.setTotalTokens(evalCount.asInt(0) + promptEvalCount.asInt(0));
            }
        } catch (Exception e) {
            response.setContent(responseBody);
        }
        return response;
    }

    @Override
    public void parseStreamLine(String line, Consumer<String> tokenConsumer) {
        parseStreamLine(line, tokenConsumer, ignored -> {});
    }

    /**
     * 解析 SSE 流式响应的一行数据（Ollama 增强版，正确分离 content 与 thinking）。
     * <p>
     * Ollama /api/chat 流式协议中，每条 chunk 可同时携带 {@code message.content}（正式回答）
     * 和 {@code message.thinking}（思考过程增量）。本方法将两者分别路由至对应消费者：
     * <ul>
     *     <li>{@code tokenConsumer}：接收正式回答增量（content），用于输出给业务方；</li>
     *     <li>{@code reasoningContentConsumer}：接收思考增量（thinking），
     *         供 {@code DefaultAiClient} 累积到 {@code fullReasoning}。</li>
     * </ul>
     * </p>
     * <p>
     * 注意：Ollama 在非思考模型（think=false）的流式响应中不携带 thinking 字段，
     * 此时 reasoningContentConsumer 不会被调用，全量内容均经 tokenConsumer 输出。
     * </p>
     */
    @Override
    public void parseStreamLine(String line, Consumer<String> tokenConsumer,
                                Consumer<String> reasoningContentConsumer) {
        if (line == null || line.isEmpty() || tokenConsumer == null) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(line);
            JsonNode message = node.path("message");
            // 解析文本内容增量（正式回答）
            if (message.has("content")) {
                String content = message.path("content").asText("");
                if (!content.isEmpty()) {
                    tokenConsumer.accept(content);
                }
            }
            // 解析思考过程增量（官方 /api/chat 流式响应 message.thinking 字段，think=true 时存在）
            // 注意：thinking 必须通过 reasoningContentConsumer 路由，不能混入 tokenConsumer，
            // 否则流式输出会将思考内容也展示给用户。
            if (message.has("thinking")) {
                String thinking = message.path("thinking").asText("");
                if (!thinking.isEmpty() && reasoningContentConsumer != null) {
                    reasoningContentConsumer.accept(thinking);
                }
            }
            // 解析工具调用增量（官方 /api/chat 流式响应 message.tool_calls 数组）
            // 每个 tool_call 含 id、function.name、function.arguments（增量累积）
            JsonNode toolCallsNode = message.path("tool_calls");
            if (toolCallsNode.isArray() && toolCallsNode.size() > 0) {
                for (JsonNode tc : toolCallsNode) {
                    JsonNode fn = tc.path("function");
                    String name = fn.path("name").asText(null);
                    String args = fn.path("arguments").asText("");
                    if (name != null && !name.isEmpty()) {
                        tokenConsumer.accept("[TOOL_CALL:" + name + "(" + args + ")]");
                    }
                }
            }
            // 如果 done=true，表示流结束
            if (node.path("done").asBoolean(false)) {
                // 可以在此处发送结束标记
            }
        } catch (Exception ignored) {
            // 非 JSON 行忽略
        }
    }

    /**
     * Ollama 流式工具调用解析（去重版本）
     * <p>
     * Ollama /api/chat 流式协议中，每条 chunk 的 message.tool_calls 是完整对象
     * （非 OpenAI 的分片增量格式），重复处理会导致同一 tool_call 被累加多次。
     * 本方法通过 {@link StreamToolCallAccumulator#isDuplicateOrComplete(int)} 跳过已完成的条目。
     * </p>
     */
    @Override
    public void parseStreamToolCalls(String line, StreamToolCallAccumulator accumulator) {
        if (line == null || line.isEmpty() || accumulator == null) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(line);
            JsonNode message = node.path("message");
            JsonNode toolCallsNode = message.path("tool_calls");
            if (!toolCallsNode.isArray() || toolCallsNode.size() == 0) {
                return;
            }
            for (JsonNode tc : toolCallsNode) {
                int index = tc.path("index").asInt(0);
                // Ollama 每条 chunk 的 tool_calls 是完整对象，跳过已完成的条目避免重复
                if (accumulator.isDuplicateOrComplete(index)) {
                    continue;
                }
                // Ollama 格式：id/name/arguments 在顶层，无 function 嵌套（不同于 OpenAI 的 delta 增量格式）
                AiMessage.ToolCall call = new AiMessage.ToolCall();
                call.setId(tc.path("id").asText(null));
                call.setName(tc.path("function").path("name").asText(
                        tc.path("name").asText(null)));
                call.setArguments(tc.path("function").path("arguments").asText(
                        tc.path("arguments").asText("")));
                accumulator.addCompleteCall(index, call);
            }
        } catch (Exception ignored) {
            // 非 JSON 行或解析失败时忽略
        }
    }

    /**
     * 将 AiMessage 转换为 API 请求体中的 JSON 对象
     * <p>function calling 场景下：
     * <ul>
     *     <li>role=tool 的消息包含 tool_call_id 字段</li>
     *     <li>role=assistant 且携带 toolCalls 的消息包含 tool_calls 数组</li>
     * </ul>
     */
    private Map<String, Object> toMessageJson(AiMessage msg) {
        Map<String, Object> m = new HashMap<>();
        m.put("role", msg.getRole());
        // role=tool 时必须携带 tool_call_id
        if ("tool".equals(msg.getRole()) && msg.getToolCallId() != null) {
            m.put("tool_call_id", msg.getToolCallId());
        }
        // assistant 携带 tool_calls 时追加 tool_calls 数组
        if (MessageRole.ASSISTANT.getValue().equals(msg.getRole())
                && msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
            List<Map<String, Object>> toolCallsJson = new ArrayList<>();
            for (AiMessage.ToolCall tc : msg.getToolCalls()) {
                Map<String, Object> tcJson = new HashMap<>();
                tcJson.put("id", tc.getId());
                Map<String, Object> functionJson = new HashMap<>();
                functionJson.put("name", tc.getName());
                functionJson.put("arguments", tc.getArguments());
                tcJson.put("function", functionJson);
                toolCallsJson.add(tcJson);
            }
            m.put("tool_calls", toolCallsJson);
            // content 可为空（模型只返回 tool_calls 时 content 通常为 null）
            if (msg.getContent() != null && !msg.getContent().isEmpty()) {
                m.put("content", msg.getContent());
            } else {
                m.put("content", "");
            }
        } else {
            m.put("content", msg.getContent() != null ? msg.getContent() : "");
        }

        // reasoning content → Ollama thinking 字段
        // 官方文档要求：工具调用场景下下一轮请求必须回传 thinking，否则模型行为异常
        if (MessageRole.ASSISTANT.getValue().equals(msg.getRole())
                && msg.getReasoningContent() != null && !msg.getReasoningContent().isEmpty()) {
            m.put("thinking", msg.getReasoningContent());
        }
        return m;
    }

    /**
     * 按 Ollama 官方文档应用 think 参数（/api/chat 的 think 字段）：
     * <ul>
     *     <li>显式 true → {@code "think": true}；</li>
     *     <li>显式 false → {@code "think": false}（思考型模型默认可能开启思考，需显式关闭）；</li>
     *     <li>enable=true 且配置 level → {@code "think": "<level>"}（字符串等级由模型定义，
     *         如 gpt-oss 的 low / medium / high，需与 /api/show 查询到的支持值一致）；</li>
     *     <li>未配置 → 不发送（使用模型默认行为）。</li>
     * </ul>
     */
    @Override
    public void applyThinking(Map<String, Object> body, ChatRequest request, AiCustomProperties props) {
        Boolean enable = resolveThinkingEnable(request, props);
        if (enable == null) {
            return;
        }
        String level = props.getThinking() != null ? props.getThinking().getLevel() : null;
        // 业务方通过 custom-params / extraParams 显式传入时不覆盖（同名键以业务方传入为准）
        if (Boolean.TRUE.equals(enable) && level != null && !level.isEmpty()) {
            if (!body.containsKey("think")) {
                body.put("think", level);
            }
        } else if (!body.containsKey("think")) {
            body.put("think", enable);
        }
    }

    /**
     * 解析思考模式开关：request 级配置优先于全局配置
     */
    private Boolean resolveThinkingEnable(ChatRequest request, AiCustomProperties props) {
        if (request.getThinking() != null) {
            return request.getThinking();
        }
        if (props.getThinking() != null) {
            return props.getThinking().getEnable();
        }
        return null;
    }

    @Override
    public String getHealthCheckPath() {
        // Ollama 使用模型列表接口做健康探测
        return "/api/tags";
    }
}
