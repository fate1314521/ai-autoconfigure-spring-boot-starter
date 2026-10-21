package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.adapter.AiProviderAdapterRegistry;
import com.ai.autoconfigure.adapter.DeepSeekAdapter;
import com.ai.autoconfigure.adapter.OllamaAdapter;
import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.adapter.QwenAdapter;
import com.ai.autoconfigure.adapter.VolcEngineAdapter;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.model.StreamToolCallAccumulator;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.AiInstanceProperties;
import com.ai.autoconfigure.tool.AiTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 厂商适配器参数单元测试
 * <p>
 * 结合各厂商官方文档验证请求参数映射的正确性：
 * <ul>
 *     <li>OpenAI: 推理模型 max_completion_tokens / temperature 兼容、reasoning_effort、reasoning_content 解析</li>
 *     <li>DeepSeek: thinking {type} 开关与 reasoning_effort</li>
 *     <li>Qwen: enable_thinking 显式开关</li>
 *     <li>Ollama: options.temperature / num_predict 与 think 参数</li>
 *     <li>注册表: 注册/查找/覆盖/未知厂商异常</li>
 *     <li>多实例 mergeTo: thinking 覆盖不污染全局配置</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
class AdapterParamTest {

    private final ObjectMapper mapper = new ObjectMapper();

    // ==================== OpenAI ====================

    @Test
    void openai_normalModel_shouldSendMaxTokensAndTemperature() throws Exception {
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiCustomProperties props = baseProps("gpt-4o");
        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("model").asText()).isEqualTo("gpt-4o");
        assertThat(node.path("max_tokens").asInt()).isEqualTo(1024);
        assertThat(node.path("temperature").asDouble()).isEqualTo(0.7);
        assertThat(node.has("max_completion_tokens")).isFalse();
    }

    @Test
    void openai_reasoningModel_shouldUseMaxCompletionTokensAndSkipTemperature() throws Exception {
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiCustomProperties props = baseProps("gpt-5");
        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 官方: 推理模型不支持 max_tokens 与自定义 temperature
        assertThat(node.has("max_tokens")).isFalse();
        assertThat(node.has("temperature")).isFalse();
        assertThat(node.path("max_completion_tokens").asInt()).isEqualTo(1024);
    }

    @Test
    void openai_oSeriesModel_shouldUseMaxCompletionTokens() throws Exception {
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiCustomProperties props = baseProps("o3-mini");
        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.has("max_tokens")).isFalse();
        assertThat(node.path("max_completion_tokens").asInt()).isEqualTo(1024);
    }

    @Test
    void openai_explicitMaxCompletionTokensParam_shouldNotSendMaxTokens() throws Exception {
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiCustomProperties props = baseProps("my-future-model");
        props.setCustomParams(Collections.singletonMap("max_completion_tokens", 2048));
        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 业务方显式传入 max_completion_tokens 时不再发送 max_tokens
        assertThat(node.has("max_tokens")).isFalse();
        assertThat(node.has("max_completion_tokens")).isFalse();
    }

    @Test
    void openai_parseResponse_shouldCaptureReasoningContent() {
        OpenAiAdapter adapter = new OpenAiAdapter();
        String json = "{\"id\":\"1\",\"model\":\"deepseek-reasoner\",\"choices\":[{\"message\":{\"role\":\"assistant\","
                + "\"content\":\"答案\",\"reasoning_content\":\"思考过程\"}}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":3}}";
        ChatResponse response = adapter.parseResponse(json);
        assertThat(response.getContent()).isEqualTo("答案");
        assertThat(response.getReasoningContent()).isEqualTo("思考过程");
        assertThat(response.getTotalTokens()).isEqualTo(3);
    }

    @Test
    void openai_thinkingLevel_shouldMapToReasoningEffort() throws Exception {
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiCustomProperties props = baseProps("gpt-4o");
        props.getThinking().setEnable(true);
        props.getThinking().setLevel("high");
        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("reasoning_effort").asText()).isEqualTo("high");
    }

    // ==================== DeepSeek ====================

    @Test
    void deepseek_thinkingEnabledWithoutLevel_shouldSendThinkingEnabled() throws Exception {
        DeepSeekAdapter adapter = new DeepSeekAdapter();
        AiCustomProperties props = baseProps("deepseek-chat");
        props.getThinking().setEnable(true);

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 官方: "thinking": {"type": "enabled"/"disabled"}
        assertThat(node.path("thinking").path("type").asText()).isEqualTo("enabled");
        assertThat(node.has("reasoning_effort")).isFalse();
        // DeepSeek 官方 max_tokens 仍有效
        assertThat(node.path("max_tokens").asInt()).isEqualTo(1024);
    }

    @Test
    void deepseek_thinkingEnabledWithLevel_shouldSendReasoningEffort() throws Exception {
        DeepSeekAdapter adapter = new DeepSeekAdapter();
        AiCustomProperties props = baseProps("deepseek-chat");
        props.getThinking().setEnable(true);
        props.getThinking().setLevel("high");

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 官方: reasoning_effort low/high/max 开启思考并控制强度
        assertThat(node.path("reasoning_effort").asText()).isEqualTo("high");
        assertThat(node.has("thinking")).isFalse();
    }

    @Test
    void deepseek_thinkingDisabled_shouldSendThinkingDisabled() throws Exception {
        DeepSeekAdapter adapter = new DeepSeekAdapter();
        AiCustomProperties props = baseProps("deepseek-chat");
        props.getThinking().setEnable(false);

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 默认 enabled，显式关闭必须发送 disabled
        assertThat(node.path("thinking").path("type").asText()).isEqualTo("disabled");
    }

    @Test
    void deepseek_thinkingUnconfigured_shouldSendNothing() throws Exception {
        DeepSeekAdapter adapter = new DeepSeekAdapter();
        AiCustomProperties props = baseProps("deepseek-chat");

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.has("thinking")).isFalse();
        assertThat(node.has("reasoning_effort")).isFalse();
    }

    @Test
    void deepseek_levelNone_shouldDisableThinking() throws Exception {
        DeepSeekAdapter adapter = new DeepSeekAdapter();
        AiCustomProperties props = baseProps("deepseek-chat");
        props.getThinking().setEnable(true);
        props.getThinking().setLevel("none");

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 官方 API 参考: reasoning_effort 取值仅 high/max（不含 none），关闭思考应走 thinking.type=disabled
        assertThat(node.has("reasoning_effort")).isFalse();
        assertThat(node.path("thinking").path("type").asText()).isEqualTo("disabled");
    }

    @Test
    void thinkingParams_businessExplicitParams_shouldWin() throws Exception {
        // 业务方通过 extraParams 显式传入思考参数时，同名键以业务方传入为准（openai/deepseek/qwen/ollama 一致）
        // 测试中手动 putAll 模拟 DefaultAiClient.applyCustomParams 的合并顺序（先合并后 applyThinking）

        // OpenAI: 全局 thinking.level=high，业务方显式传 reasoning_effort=medium
        OpenAiAdapter openai = new OpenAiAdapter();
        AiCustomProperties openaiProps = baseProps("gpt-4o");
        openaiProps.getThinking().setEnable(true);
        openaiProps.getThinking().setLevel("high");
        ChatRequest openaiRequest = new ChatRequest("hi");
        openaiRequest.setExtraParams(new HashMap<>(Collections.singletonMap("reasoning_effort", "medium")));
        Map<String, Object> openaiBody = openai.buildRequestBody(openaiRequest, openaiProps);
        openaiBody.putAll(openaiRequest.getExtraParams());
        openai.applyThinking(openaiBody, openaiRequest, openaiProps);
        assertThat(mapper.readTree(mapper.writeValueAsString(openaiBody)).path("reasoning_effort").asText())
                .isEqualTo("medium");

        // DeepSeek: 全局 thinking.level=high，业务方显式传 reasoning_effort=max
        DeepSeekAdapter deepseek = new DeepSeekAdapter();
        AiCustomProperties deepseekProps = baseProps("deepseek-chat");
        deepseekProps.getThinking().setEnable(true);
        deepseekProps.getThinking().setLevel("high");
        ChatRequest deepseekRequest = new ChatRequest("hi");
        deepseekRequest.setExtraParams(new HashMap<>(Collections.singletonMap("reasoning_effort", "max")));
        Map<String, Object> deepseekBody = deepseek.buildRequestBody(deepseekRequest, deepseekProps);
        deepseekBody.putAll(deepseekRequest.getExtraParams());
        deepseek.applyThinking(deepseekBody, deepseekRequest, deepseekProps);
        assertThat(mapper.readTree(mapper.writeValueAsString(deepseekBody)).path("reasoning_effort").asText())
                .isEqualTo("max");

        // Qwen: 全局 thinking.enable=true，业务方显式传 enable_thinking=false
        QwenAdapter qwen = new QwenAdapter();
        AiCustomProperties qwenProps = baseProps("qwen3-max");
        qwenProps.getThinking().setEnable(true);
        ChatRequest qwenRequest = new ChatRequest("hi");
        qwenRequest.setExtraParams(new HashMap<>(Collections.singletonMap("enable_thinking", false)));
        Map<String, Object> qwenBody = qwen.buildRequestBody(qwenRequest, qwenProps);
        qwenBody.putAll(qwenRequest.getExtraParams());
        qwen.applyThinking(qwenBody, qwenRequest, qwenProps);
        assertThat(mapper.readTree(mapper.writeValueAsString(qwenBody)).path("enable_thinking").asBoolean())
                .isFalse();

        // Ollama: 全局 thinking.enable=false，业务方显式传 think=true
        OllamaAdapter ollama = new OllamaAdapter();
        AiCustomProperties ollamaProps = baseProps("qwen3");
        ollamaProps.getThinking().setEnable(false);
        ChatRequest ollamaRequest = new ChatRequest("hi");
        ollamaRequest.setExtraParams(new HashMap<>(Collections.singletonMap("think", true)));
        Map<String, Object> ollamaBody = ollama.buildRequestBody(ollamaRequest, ollamaProps);
        ollamaBody.putAll(ollamaRequest.getExtraParams());
        ollama.applyThinking(ollamaBody, ollamaRequest, ollamaProps);
        assertThat(mapper.readTree(mapper.writeValueAsString(ollamaBody)).path("think").asBoolean())
                .isTrue();
    }

    @Test
    void deepseek_toolCallHistory_shouldPreserveReasoningContent() {
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiMessage assistantWithReasoning = AiMessage.assistant(
                "正在查询天气...",
                "我需要调用 get_weather 工具来获取北京今天的天气情况");
        List<AiMessage.ToolCall> toolCalls = new ArrayList<>();
        toolCalls.add(new AiMessage.ToolCall("tc-1", "get_weather", "{\"city\":\"北京\"}"));
        assistantWithReasoning.setToolCalls(toolCalls);
        ChatRequest request = new ChatRequest("北京天气怎么样？");
        request.setHistory(new ArrayList<>(Collections.singletonList(assistantWithReasoning)));
        Map<String, Object> body = adapter.buildRequestBody(request, baseProps("deepseek-chat"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) body.get("messages");
        Map<String, Object> lastHistMsg = messages.get(messages.size() - 2);
        assertThat(lastHistMsg.get("role")).isEqualTo("assistant");
        assertThat(lastHistMsg).containsKey("reasoning_content");
        assertThat(lastHistMsg.get("reasoning_content"))
                .isEqualTo("我需要调用 get_weather 工具来获取北京今天的天气情况");
        assertThat(lastHistMsg).containsKey("tool_calls");
    }

    @Test
    void functionCalling_parallelToolsAndToolChoice_shouldBeTransmitted() throws Exception {
        // DeepSeek / Qwen / OpenAI 官方均支持 parallel_tool_calls 与 tool_choice
        OpenAiAdapter adapter = new OpenAiAdapter();
        AiCustomProperties props = baseProps("deepseek-chat");
        ChatRequest request = new ChatRequest("北京和上海天气怎么样？");
        request.setParallelToolCalls(true);
        request.setToolChoice("auto");
        Map<String, Object> body = adapter.buildRequestBody(request, props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("parallel_tool_calls").asBoolean()).isTrue();
        assertThat(node.path("tool_choice").asText()).isEqualTo("auto");

        // 强制指定工具的对象形式
        ChatRequest forced = new ChatRequest("查天气");
        Map<String, Object> toolChoiceObj = new HashMap<>();
        toolChoiceObj.put("type", "function");
        Map<String, Object> function = new HashMap<>();
        function.put("name", "get_weather");
        toolChoiceObj.put("function", function);
        forced.setToolChoice(toolChoiceObj);
        Map<String, Object> body2 = adapter.buildRequestBody(forced, props);
        JsonNode node2 = mapper.readTree(mapper.writeValueAsString(body2));
        assertThat(node2.path("tool_choice").path("type").asText()).isEqualTo("function");
        assertThat(node2.path("tool_choice").path("function").path("name").asText()).isEqualTo("get_weather");

        // Qwen 同样透传（继承 OpenAiAdapter）
        QwenAdapter qwen = new QwenAdapter();
        ChatRequest qwenReq = new ChatRequest("hi");
        qwenReq.setParallelToolCalls(false);
        JsonNode qwenNode = mapper.readTree(
                mapper.writeValueAsString(qwen.buildRequestBody(qwenReq, baseProps("qwen3-max"))));
        assertThat(qwenNode.path("parallel_tool_calls").asBoolean()).isFalse();
    }

    // ==================== Qwen ====================


    @Test
    void qwen_thinkingEnabled_shouldSendEnableThinkingTrue() throws Exception {
        QwenAdapter adapter = new QwenAdapter();
        AiCustomProperties props = baseProps("qwen3-max");
        props.getThinking().setEnable(true);

        ChatRequest request = new ChatRequest("hi");
        request.setStream(true); // Qwen thinking 模式要求流式调用
        Map<String, Object> body = adapter.buildRequestBody(request, props);
        adapter.applyThinking(body, request, props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("enable_thinking").asBoolean()).isTrue();
    }

    @Test
    void qwen_thinkingDisabled_shouldSendEnableThinkingFalse() throws Exception {
        QwenAdapter adapter = new QwenAdapter();
        AiCustomProperties props = baseProps("qwen3-max");
        props.getThinking().setEnable(false);

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 混合思考模型必须显式设置 enable_thinking=false 才能关闭思考
        assertThat(node.path("enable_thinking").asBoolean()).isFalse();
    }

    @Test
    void qwen_thinkingUnconfigured_shouldSendNothing() throws Exception {
        QwenAdapter adapter = new QwenAdapter();
        AiCustomProperties props = baseProps("qwen-turbo");

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.has("enable_thinking")).isFalse();
    }

    @Test
    void qwen_endpoint_shouldUseDashScopeCompatibleMode() {
        QwenAdapter adapter = new QwenAdapter();
        AiCustomProperties props = baseProps("qwen3-max");
        props.setBaseUrl(null);
        assertThat(adapter.buildEndpoint(props))
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions");
    }

    @Test
    void streamToolCallAccumulator_shouldAggregateChunkedArguments() throws Exception {
        // DeepSeek / Qwen 流式工具调用：tool_calls 分块增量返回，arguments 需按 index 拼接
        StreamToolCallAccumulator acc = new StreamToolCallAccumulator();
        OpenAiAdapter adapter = new OpenAiAdapter();

        // chunk 1: index=0 首次返回 id 与 function.name，arguments 为片段 {"city":"北
        adapter.parseStreamToolCalls(line(0, "call_a", "get_weather", "{\"city\":\"北"), acc);
        // chunk 2: 同一 index=0 续接 arguments 京"}
        adapter.parseStreamToolCalls(line(0, null, null, "京\"}"), acc);
        // 并行工具调用新 index=1
        adapter.parseStreamToolCalls(line(1, "call_b", "get_time", "{}"), acc);

        assertThat(acc.isStarted()).isTrue();
        List<AiMessage.ToolCall> calls = acc.resolve();
        assertThat(calls).hasSize(2);
        // 按 index 顺序返回
        assertThat(calls.get(0).getId()).isEqualTo("call_a");
        assertThat(calls.get(0).getName()).isEqualTo("get_weather");
        assertThat(calls.get(0).getArguments()).isEqualTo("{\"city\":\"北京\"}");
        assertThat(calls.get(1).getId()).isEqualTo("call_b");
        assertThat(calls.get(1).getName()).isEqualTo("get_time");
        assertThat(calls.get(1).getArguments()).isEqualTo("{}");
    }

    @Test
    void streamToolCallAccumulator_shouldBeInheritedByDeepSeekAndQwen() throws Exception {
        StreamToolCallAccumulator acc = new StreamToolCallAccumulator();
        new DeepSeekAdapter().parseStreamToolCalls(line(0, "c1", "get_weather", "{\"city\":\"北京\"}"), acc);
        assertThat(acc.resolve()).hasSize(1);
        assertThat(acc.resolve().get(0).getName()).isEqualTo("get_weather");

        StreamToolCallAccumulator acc2 = new StreamToolCallAccumulator();
        new QwenAdapter().parseStreamToolCalls(line(0, "c1", "get_weather", "{\"city\":\"北京\"}"), acc2);
        assertThat(acc2.resolve()).hasSize(1);
        assertThat(acc2.resolve().get(0).getId()).isEqualTo("c1");
    }

    /**
     * 构造一行 SSE delta 数据（含 tool_calls），用于流式工具调用测试
     *
     * @param index 工具调用分片的 index（续接同一工具调用时传相同值）
     */
    private String line(int index, String id, String name, String args) throws Exception {
        ObjectNode delta = mapper.createObjectNode();
        ArrayNode toolCalls = delta.putArray("tool_calls");
        ObjectNode tc = toolCalls.addObject();
        if (id != null) {
            tc.put("id", id);
        }
        tc.put("index", index);
        ObjectNode fn = tc.putObject("function");
        if (name != null) {
            fn.put("name", name);
        }
        fn.put("arguments", args);
        ObjectNode choice = mapper.createObjectNode();
        choice.set("delta", delta);
        ObjectNode root = mapper.createObjectNode();
        root.putArray("choices").add(choice);
        return mapper.writeValueAsString(root);
    }

    // ==================== VolcEngine ====================

    @Test
    void volcengine_endpoint_shouldUseDefaultBaseUrl() {
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        AiCustomProperties props = baseProps("ep-doubao-seed-1-6");
        props.setBaseUrl(null);
        assertThat(adapter.buildEndpoint(props))
                .isEqualTo("https://ark.cn-beijing.volces.com/api/v3/chat/completions");
    }

    @Test
    void volcengine_endpoint_customBaseUrl() {
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        AiCustomProperties props = baseProps("ep-doubao");
        props.setBaseUrl("https://ark.cn-shanghai.volces.com/api/v3");
        assertThat(adapter.buildEndpoint(props))
                .isEqualTo("https://ark.cn-shanghai.volces.com/api/v3/chat/completions");
    }

    @Test
    void volcengine_thinkingEnabledWithToolCalls_shouldSendThinkingTypeAndTools() throws Exception {
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        AiCustomProperties props = baseProps("ep-doubao-seed-1-6-thinking");
        props.getThinking().setEnable(true);
        // ep-xxx-thinking 后缀为火山方舟推理模型命名约定，需注册为推理模型关键词
        props.setReasoningModelKeywords(Arrays.asList("r1", "deepseek-r", "thinking"));

        ChatRequest request = new ChatRequest("查天气");
        request.setTools(Arrays.asList(new ChatRequest.ToolDefinition(
                "get_weather", "查询天气", "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}")));
        Map<String, Object> body = adapter.buildRequestBody(request, props);
        adapter.applyThinking(body, request, props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // thinking.type = enabled（火山方舟格式）
        assertThat(node.path("thinking").path("type").asText()).isEqualTo("enabled");
        assertThat(node.has("reasoning_effort")).isFalse();
        // tools 正常透传（OpenAI 兼容格式）
        assertThat(node.path("tools").isArray()).isTrue();
        assertThat(node.path("tools").get(0).path("function").path("name").asText()).isEqualTo("get_weather");
        // 火山方舟推理模型不发送 temperature，改用 max_completion_tokens
        assertThat(node.has("temperature")).isFalse();
        assertThat(node.path("max_completion_tokens").asInt()).isEqualTo(1024);
    }

    @Test
    void volcengine_thinkingDisabled_shouldSendDisabledAndNoTemperature() throws Exception {
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        AiCustomProperties props = baseProps("ep-doubao-seed-1-6-thinking");
        props.getThinking().setEnable(false);
        props.setReasoningModelKeywords(Arrays.asList("r1", "deepseek-r", "thinking"));

        Map<String, Object> body = adapter.buildRequestBody(
                new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("thinking").path("type").asText()).isEqualTo("disabled");
        assertThat(node.has("temperature")).isFalse();
        assertThat(node.path("max_completion_tokens").asInt()).isEqualTo(1024);
    }

    @Test
    void volcengine_toolCallHistory_shouldPreserveReasoningContent() {
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        AiMessage assistantWithReasoning = AiMessage.assistant(
                "正在查询天气...",
                "我需要调用 get_weather 工具来获取北京今天的天气情况");
        List<AiMessage.ToolCall> toolCalls = new ArrayList<>();
        toolCalls.add(new AiMessage.ToolCall("tc-1", "get_weather", "{\"city\":\"北京\"}"));
        assistantWithReasoning.setToolCalls(toolCalls);
        ChatRequest request = new ChatRequest("北京天气怎么样？");
        request.setHistory(new ArrayList<>(Collections.singletonList(assistantWithReasoning)));
        Map<String, Object> body = adapter.buildRequestBody(request, baseProps("ep-doubao-seed-1-6-thinking"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) body.get("messages");
        Map<String, Object> lastHistMsg = messages.get(messages.size() - 2);
        assertThat(lastHistMsg.get("role")).isEqualTo("assistant");
        assertThat(lastHistMsg).containsKey("reasoning_content");
        assertThat(lastHistMsg).containsKey("tool_calls");
    }

    @Test
    void volcengine_parallelToolsAndToolChoice_shouldBeTransmitted() throws Exception {
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        AiCustomProperties props = baseProps("ep-doubao-seed-1-6");
        ChatRequest request = new ChatRequest("北京和上海天气怎么样？");
        request.setParallelToolCalls(true);
        request.setToolChoice("auto");
        Map<String, Object> body = adapter.buildRequestBody(request, props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("parallel_tool_calls").asBoolean()).isTrue();
        assertThat(node.path("tool_choice").asText()).isEqualTo("auto");
    }

    @Test
    void volcengine_streamToolCalls_shouldAggregateCorrectly() throws Exception {
        StreamToolCallAccumulator acc = new StreamToolCallAccumulator();
        VolcEngineAdapter adapter = new VolcEngineAdapter();
        adapter.parseStreamToolCalls(line(0, "call_a", "get_weather", "{\"city\":\"北京\"}"), acc);
        List<AiMessage.ToolCall> calls = acc.resolve();
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).getName()).isEqualTo("get_weather");
        assertThat(calls.get(0).getId()).isEqualTo("call_a");
    }

    // ==================== Ollama ====================

    @Test
    void ollama_shouldSendOptionsTemperatureAndNumPredict() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();
        AiCustomProperties props = baseProps("llama3");
        props.setBaseUrl("http://localhost:11434");
        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        // 官方: /api/chat 通过 options 传递模型参数
        assertThat(node.path("options").path("temperature").asDouble()).isEqualTo(0.7);
        assertThat(node.path("options").path("num_predict").asInt()).isEqualTo(1024);
        assertThat(node.path("stream").asBoolean()).isFalse();
    }

    @Test
    void ollama_thinkExplicitTrueAndFalse() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();

        AiCustomProperties enabled = baseProps("qwen3");
        enabled.getThinking().setEnable(true);
        Map<String, Object> bodyEnabled = adapter.buildRequestBody(new ChatRequest("hi"), enabled);
        adapter.applyThinking(bodyEnabled, new ChatRequest("hi"), enabled);
        assertThat(mapper.readTree(mapper.writeValueAsString(bodyEnabled)).path("think").asBoolean()).isTrue();

        AiCustomProperties disabled = baseProps("qwen3");
        disabled.getThinking().setEnable(false);
        Map<String, Object> bodyDisabled = adapter.buildRequestBody(new ChatRequest("hi"), disabled);
        adapter.applyThinking(bodyDisabled, new ChatRequest("hi"), disabled);
        // 思考型模型默认可能开启思考，需显式发送 false 关闭
        assertThat(mapper.readTree(mapper.writeValueAsString(bodyDisabled)).path("think").asBoolean()).isFalse();
    }

    @Test
    void ollama_thinkLevel_shouldSendStringLevel() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();
        AiCustomProperties props = baseProps("gpt-oss");
        props.getThinking().setEnable(true);
        props.getThinking().setLevel("medium");

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

        JsonNode node = mapper.readTree(mapper.writeValueAsString(body));
        assertThat(node.path("think").asText()).isEqualTo("medium");
    }

    @Test
    void ollama_parseResponse_shouldCaptureThinking() {
        OllamaAdapter adapter = new OllamaAdapter();
        String json = "{\"model\":\"qwen3\",\"message\":{\"role\":\"assistant\",\"content\":\"答案\",\"thinking\":\"思考\"},"
                + "\"prompt_eval_count\":5,\"eval_count\":7}";
        ChatResponse response = adapter.parseResponse(json);
        assertThat(response.getContent()).isEqualTo("答案");
        assertThat(response.getReasoningContent()).isEqualTo("思考");
        assertThat(response.getPromptTokens()).isEqualTo(5);
        assertThat(response.getCompletionTokens()).isEqualTo(7);
        assertThat(response.getTotalTokens()).isEqualTo(12);
    }

    @Test
    void ollama_healthCheckPath_shouldBeApiTags() {
        assertThat(new OllamaAdapter().getHealthCheckPath()).isEqualTo("/api/tags");
    }

    @Test
    void ollama_toMessageJson_shouldIncludeThinkingForAssistantWithReasoning() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();
        AiCustomProperties props = baseProps("qwen3");
        props.getThinking().setEnable(true);

        // 构造带 reasoningContent + toolCalls 的 assistant 消息（模拟工具调用场景）
        ChatRequest request = new ChatRequest("查询天气");
        request.setTools(Arrays.asList(new ChatRequest.ToolDefinition(
                "get_weather", "查询天气", "{\"type\":\"object\",\"properties\":{}}")));
        AiMessage assistantWithReasoning = AiMessage.assistant("正在查询...", "这是模型的思考过程");
        assistantWithReasoning.setToolCalls(Arrays.asList(new AiMessage.ToolCall("call_1", "get_weather", "{}")));
        request.setHistory(Arrays.asList(
                AiMessage.user("查询天气"),
                assistantWithReasoning));

        Map<String, Object> body = adapter.buildRequestBody(request, props);
        JsonNode msgs = mapper.readTree(mapper.writeValueAsString(body)).path("messages");

        // 第二条 assistant 消息应包含 thinking 和 tool_calls
        JsonNode assistantMsg = msgs.get(1);
        assertThat(assistantMsg.path("role").asText()).isEqualTo("assistant");
        assertThat(assistantMsg.path("thinking").asText()).isEqualTo("这是模型的思考过程");
        assertThat(assistantMsg.path("tool_calls").isArray()).isTrue();
        assertThat(assistantMsg.path("tool_calls").get(0).path("function").path("name").asText())
                .isEqualTo("get_weather");
    }

    @Test
    void ollama_toMessageJson_shouldIncludeThinkingWithoutToolCalls() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();
        AiCustomProperties props = baseProps("qwen3");

        ChatRequest request = new ChatRequest("hi");
        request.setHistory(Arrays.asList(
                AiMessage.user("hi"),
                AiMessage.assistant("Hello!", "我在思考这个问题...")));

        Map<String, Object> body = adapter.buildRequestBody(request, props);
        JsonNode msgs = mapper.readTree(mapper.writeValueAsString(body)).path("messages");
        JsonNode assistantMsg = msgs.get(1);
        assertThat(assistantMsg.path("thinking").asText()).isEqualTo("我在思考这个问题...");
        // 无 tool_calls 时不应报错，content 正常
        assertThat(assistantMsg.path("content").asText()).isEqualTo("Hello!");
    }

    @Test
    void ollama_streamToolCalls_shouldDeduplicateCompleteCalls() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();
        StreamToolCallAccumulator acc = new StreamToolCallAccumulator();

        // Ollama 每条 chunk 的 tool_calls 是完整对象，多次出现同一 index 不应重复累加
        String chunk1 = ollamaToolCallLine(0, "call_a", "get_weather", "{\"city\":\"北京\"}");
        String chunk2 = ollamaToolCallLine(0, "call_a", "get_weather", "{\"city\":\"北京\"}"); // 重复 chunk

        adapter.parseStreamToolCalls(chunk1, acc);
        adapter.parseStreamToolCalls(chunk2, acc);

        List<AiMessage.ToolCall> calls = acc.resolve();
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).getId()).isEqualTo("call_a");
        assertThat(calls.get(0).getName()).isEqualTo("get_weather");
    }

    @Test
    void ollama_streamToolCalls_shouldAccumulateNewCallsInSubsequentChunks() throws Exception {
        OllamaAdapter adapter = new OllamaAdapter();
        StreamToolCallAccumulator acc = new StreamToolCallAccumulator();

        // 第一条 chunk：tool_call_0
        String chunk1 = ollamaToolCallLine(0, "call_a", "get_weather", "{\"city\":\"北京\"}");
        // 第二条 chunk：tool_call_0 重复 + 新增 tool_call_1
        String chunk2 = ollamaToolCallLine(1, "call_b", "get_time", "{}");

        adapter.parseStreamToolCalls(chunk1, acc);
        adapter.parseStreamToolCalls(chunk2, acc);

        List<AiMessage.ToolCall> calls = acc.resolve();
        assertThat(calls).hasSize(2);
        assertThat(calls.get(0).getId()).isEqualTo("call_a");
        assertThat(calls.get(1).getId()).isEqualTo("call_b");
    }

    /**
     * 构造 Ollama 流式 tool_calls chunk JSON（message.tool_calls 完整对象格式）
     */
    private String ollamaToolCallLine(int index, String id, String name, String args) throws Exception {
        ObjectNode tc = mapper.createObjectNode();
        tc.put("index", index);
        ObjectNode fn = tc.putObject("function");
        fn.put("name", name);
        fn.put("arguments", args);
        tc.put("id", id);
        tc.put("type", "function");
        ObjectNode msg = mapper.createObjectNode();
        msg.set("tool_calls", mapper.convertValue(Arrays.asList(tc), ArrayNode.class));
        ObjectNode root = mapper.createObjectNode();
        root.set("message", msg);
        return mapper.writeValueAsString(root);
    }

    // ==================== 注册表 ====================

    @Test
    void registry_shouldRegisterLookupAndOverride() {
        AiProviderAdapterRegistry registry = new AiProviderAdapterRegistry();
        AiClientFactory_shouldExposeBuiltins(registry);

        assertThat(registry.getProviderNames()).containsExactlyInAnyOrder("openai", "deepseek", "qwen", "ollama", "volcengine");
        assertThat(registry.getAdapter("OpenAI")).isInstanceOf(OpenAiAdapter.class);
        assertThat(registry.contains("deepseek")).isTrue();

        // 同名覆盖
        registry.register(new DeepSeekAdapter() {
            @Override
            public String buildEndpoint(AiCustomProperties props) {
                return "https://custom";
            }
        });
        assertThat(registry.getAdapter("deepseek").buildEndpoint(baseProps("m"))).isEqualTo("https://custom");
    }

    @Test
    void registry_unknownProvider_shouldThrowWithAvailableList() {
        AiProviderAdapterRegistry registry = new AiProviderAdapterRegistry();
        AiClientFactory_shouldExposeBuiltins(registry);

        assertThatThrownBy(() -> registry.getAdapter("unknown"))
                .isInstanceOf(AiException.class)
                .hasMessageContaining("AI_PROVIDER_UNSUPPORTED")
                .hasMessageContaining("openai");
    }

    @Test
    void registry_invalidAdapter_shouldThrow() {
        AiProviderAdapterRegistry registry = new AiProviderAdapterRegistry();
        assertThatThrownBy(() -> registry.register(null))
                .isInstanceOf(AiException.class);
        assertThatThrownBy(() -> registry.register(new DeepSeekAdapter() {
            @Override
            public String getProviderName() {
                return " ";
            }
        })).isInstanceOf(AiException.class);
    }

    // ==================== 多实例合并隔离 ====================

    @Test
    void mergeTo_instanceThinkingOverride_shouldNotPolluteGlobal() {
        AiCustomProperties global = baseProps("gpt-4o");
        // 全局未配置思考（enable=null）

        AiInstanceProperties instance = new AiInstanceProperties();
        instance.setThinking(true);
        instance.setModelName("gpt-5");
        AiCustomProperties merged = instance.mergeTo(global);

        // 实例合并结果: thinking=true
        assertThat(merged.getThinking().getEnable()).isTrue();
        // 全局配置不受影响（关键回归点: 修复前实例覆盖会污染全局共享对象）
        assertThat(global.getThinking().getEnable()).isNull();
    }

    @Test
    void mergeTo_globalThinkingLevel_shouldBeInherited() {
        AiCustomProperties global = baseProps("gpt-4o");
        global.getThinking().setEnable(true);
        global.getThinking().setLevel("low");

        AiInstanceProperties instance = new AiInstanceProperties();
        AiCustomProperties merged = instance.mergeTo(global);

        assertThat(merged.getThinking().getEnable()).isTrue();
        assertThat(merged.getThinking().getLevel()).isEqualTo("low");
    }

    // ==================== 辅助 ====================

    private void AiClientFactory_shouldExposeBuiltins(AiProviderAdapterRegistry registry) {
        com.ai.autoconfigure.client.AiClientFactory.createBuiltInAdapters().forEach(registry::register);
    }

    private AiCustomProperties baseProps(String model) {
        AiCustomProperties props = new AiCustomProperties();
        props.setProvider("openai");
        props.setApiKey("sk-test");
        props.setBaseUrl("https://api.openai.com/v1");
        props.setModelName(model);
        return props;
    }
}
