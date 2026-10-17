package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.model.MessageRole;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * OpenAI 适配器
 * <p>
 * 兼容 OpenAI API 协议，包括 OpenAI 官方、DeepSeek、Qwen 等 OpenAI 兼容服务。
 * 端点: POST {base-url}/chat/completions
 * </p>
 * <p>
 * 结合 OpenAI 官方文档的参数兼容处理：
 * <ul>
 *     <li>推理模型（o1 / o3 / o4 / gpt-5 系列）不支持 {@code max_tokens} 与自定义 {@code temperature}，
 *         自动改用 {@code max_completion_tokens} 并跳过 temperature；</li>
 *     <li>业务方可通过 custom-params / extraParams 显式传入 {@code max_completion_tokens}、
 *         {@code reasoning_effort} 等参数覆盖默认行为（同名键以业务方传入为准）；</li>
 *     <li>思考模式映射为 {@code reasoning_effort}（官方取值 none / minimal / low / medium / high / xhigh，
 *         由 thinking.level 直接透传）。</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class OpenAiAdapter implements AiProviderAdapter {

    protected final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String getProviderName() {
        return "openai";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        String base = props.getBaseUrl();
        // 去掉末尾斜杠
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/chat/completions";
    }

    @Override
    public Map<String, String> buildHeaders(AiCustomProperties props) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        if (props.getApiKey() != null && !props.getApiKey().isEmpty()) {
            // 鉴权头与前缀均通过配置读取，避免硬编码（默认 Authorization: Bearer xxx）
            String header = props.getAuthHeader() != null ? props.getAuthHeader() : "Authorization";
            String prefix = props.getAuthValuePrefix() != null ? props.getAuthValuePrefix() : "Bearer ";
            headers.put(header, prefix + props.getApiKey());
        }
        return headers;
    }

    @Override
    public Map<String, Object> buildRequestBody(ChatRequest request, AiCustomProperties props) {
        Map<String, Object> body = new HashMap<>();
        String model = request.getModelName() != null ? request.getModelName() : props.getModelName();
        body.put("model", model);

        // 构建 messages 数组
        List<Map<String, String>> messages = new ArrayList<>();
        if (request.getSystemPrompt() != null && !request.getSystemPrompt().isEmpty()) {
            Map<String, String> sysMsg = new HashMap<>();
            sysMsg.put("role", MessageRole.SYSTEM.getValue());
            sysMsg.put("content", request.getSystemPrompt());
            messages.add(sysMsg);
        }
        // 添加历史消息
        for (AiMessage msg : request.getHistory()) {
            Map<String, String> m = new HashMap<>();
            m.put("role", msg.getRole());
            m.put("content", msg.getContent());
            messages.add(m);
        }
        // 添加当前用户输入
        Map<String, String> userMsg = new HashMap<>();
        userMsg.put("role", MessageRole.USER.getValue());
        userMsg.put("content", request.getPrompt());
        messages.add(userMsg);

        body.put("messages", messages);

        // 采样参数（含推理模型兼容处理）
        Integer maxTokens = request.getMaxTokens() != null ? request.getMaxTokens() : props.getMaxTokens();
        Double temperature = request.getTemperature() != null ? request.getTemperature() : props.getTemperature();
        applyModelParams(body, request, props, model, maxTokens, temperature);

        // 流式
        Boolean stream = request.getStream() != null ? request.getStream() : props.getStream().isEnable();
        body.put("stream", stream);

        return body;
    }

    /**
     * 应用采样参数（结合 OpenAI 官方文档的兼容处理）
     * <p>
     * 推理模型（o1 / o3 / o4 / gpt-5 系列）不支持 {@code max_tokens} 与自定义 {@code temperature}：
     * 自动改用 {@code max_completion_tokens} 并跳过 temperature；
     * 业务方通过 custom-params / extraParams 显式传入 {@code max_completion_tokens} 时不重复发送 max_tokens。
     * 子类（DeepSeek / Qwen 等兼容服务）可覆盖此方法按各自官方文档调整。
     * </p>
     */
    protected void applyModelParams(Map<String, Object> body, ChatRequest request, AiCustomProperties props,
                                    String model, Integer maxTokens, Double temperature) {
        boolean explicitMaxCompletion = hasParam(props, request, "max_completion_tokens");
        if (isReasoningModel(model) || explicitMaxCompletion) {
            if (maxTokens != null && !explicitMaxCompletion) {
                body.put("max_completion_tokens", maxTokens);
            }
            // 推理模型仅支持默认 temperature，跳过发送
        } else {
            if (maxTokens != null) {
                body.put("max_tokens", maxTokens);
            }
            if (temperature != null) {
                body.put("temperature", temperature);
            }
        }
    }

    /**
     * 推理模型判断（按官方文档，o1 / o3 / o4 / gpt-5 系列不支持 max_tokens 与自定义 temperature）
     * <p>启发式前缀匹配；未覆盖的新模型可通过 custom-params 显式传 max_completion_tokens 走兼容路径</p>
     */
    protected boolean isReasoningModel(String model) {
        if (model == null) {
            return false;
        }
        String m = model.toLowerCase();
        return m.startsWith("o1") || m.startsWith("o3") || m.startsWith("o4") || m.startsWith("gpt-5");
    }

    /**
     * 业务方是否已显式传入某参数（custom-params 或 extraParams）
     */
    protected boolean hasParam(AiCustomProperties props, ChatRequest request, String key) {
        boolean inGlobal = props.getCustomParams() != null && props.getCustomParams().containsKey(key);
        boolean inRequest = request.getExtraParams() != null && request.getExtraParams().containsKey(key);
        return inGlobal || inRequest;
    }

    @Override
    public ChatResponse parseResponse(String responseBody) {
        ChatResponse response = new ChatResponse();
        response.setRawResponse(responseBody);
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            response.setId(root.path("id").asText(null));
            response.setModel(root.path("model").asText(null));

            // 提取 content 与思考过程（reasoning_content，DeepSeek / Qwen 等思考模式返回）
            JsonNode choices = root.path("choices");
            if (choices.isArray() && choices.size() > 0) {
                JsonNode message = choices.get(0).path("message");
                response.setContent(message.path("content").asText(""));
                if (message.hasNonNull("reasoning_content")) {
                    response.setReasoningContent(message.path("reasoning_content").asText());
                }
            }

            // 提取 usage
            JsonNode usage = root.path("usage");
            if (!usage.isMissingNode()) {
                response.setPromptTokens(usage.path("prompt_tokens").asInt(0));
                response.setCompletionTokens(usage.path("completion_tokens").asInt(0));
                response.setTotalTokens(usage.path("total_tokens").asInt(0));
            }
        } catch (Exception e) {
            response.setContent(responseBody);
        }
        return response;
    }

    @Override
    public void parseStreamLine(String line, Consumer<String> tokenConsumer) {
        if (line == null || line.isEmpty() || "null".equals(line)) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(line);
            JsonNode choices = node.path("choices");
            if (choices.isArray() && choices.size() > 0) {
                String delta = choices.get(0).path("delta").path("content").asText("");
                if (!delta.isEmpty()) {
                    tokenConsumer.accept(delta);
                }
            }
        } catch (Exception ignored) {
            // 非 JSON 行忽略
        }
    }

    @Override
    public void applyThinking(Map<String, Object> body, ChatRequest request, AiCustomProperties props) {
        Boolean enable = resolveThinkingEnable(request, props);
        // 仅在显式启用且配置了 level 时发送 reasoning_effort，避免普通模型请求报错
        // 官方取值: none / minimal / low / medium / high / xhigh（由 thinking.level 原样透传）
        // 业务方通过 custom-params / extraParams 显式传入时不覆盖（同名键以业务方传入为准）
        if (Boolean.TRUE.equals(enable) && props.getThinking() != null && props.getThinking().getLevel() != null
                && !body.containsKey("reasoning_effort")) {
            body.put("reasoning_effort", props.getThinking().getLevel());
        }
    }

    /**
     * 解析思考模式开关：request 级配置优先于全局配置
     */
    protected Boolean resolveThinkingEnable(ChatRequest request, AiCustomProperties props) {
        if (request.getThinking() != null) {
            return request.getThinking();
        }
        if (props.getThinking() != null) {
            return props.getThinking().getEnable();
        }
        return null;
    }
}
