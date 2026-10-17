package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.model.MessageRole;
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

        // 构建 messages 数组
        List<Map<String, String>> messages = new ArrayList<>();
        if (request.getSystemPrompt() != null && !request.getSystemPrompt().isEmpty()) {
            Map<String, String> sysMsg = new HashMap<>();
            sysMsg.put("role", MessageRole.SYSTEM.getValue());
            sysMsg.put("content", request.getSystemPrompt());
            messages.add(sysMsg);
        }
        for (AiMessage msg : request.getHistory()) {
            Map<String, String> m = new HashMap<>();
            m.put("role", msg.getRole());
            m.put("content", msg.getContent());
            messages.add(m);
        }
        Map<String, String> userMsg = new HashMap<>();
        userMsg.put("role", MessageRole.USER.getValue());
        userMsg.put("content", request.getPrompt());
        messages.add(userMsg);

        body.put("messages", messages);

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
        if (line == null || line.isEmpty()) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(line);
            JsonNode message = node.path("message");
            if (message.has("content")) {
                String content = message.path("content").asText("");
                if (!content.isEmpty()) {
                    tokenConsumer.accept(content);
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
