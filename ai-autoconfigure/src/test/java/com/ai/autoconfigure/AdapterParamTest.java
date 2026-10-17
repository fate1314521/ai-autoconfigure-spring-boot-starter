package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.adapter.AiProviderAdapterRegistry;
import com.ai.autoconfigure.adapter.DeepSeekAdapter;
import com.ai.autoconfigure.adapter.OllamaAdapter;
import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.adapter.QwenAdapter;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.AiInstanceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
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

    // ==================== Qwen ====================

    @Test
    void qwen_thinkingEnabled_shouldSendEnableThinkingTrue() throws Exception {
        QwenAdapter adapter = new QwenAdapter();
        AiCustomProperties props = baseProps("qwen3-max");
        props.getThinking().setEnable(true);

        Map<String, Object> body = adapter.buildRequestBody(new ChatRequest("hi"), props);
        adapter.applyThinking(body, new ChatRequest("hi"), props);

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

    // ==================== 注册表 ====================

    @Test
    void registry_shouldRegisterLookupAndOverride() {
        AiProviderAdapterRegistry registry = new AiProviderAdapterRegistry();
        AiClientFactory_shouldExposeBuiltins(registry);

        assertThat(registry.getProviderNames()).containsExactlyInAnyOrder("openai", "deepseek", "qwen", "ollama");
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
