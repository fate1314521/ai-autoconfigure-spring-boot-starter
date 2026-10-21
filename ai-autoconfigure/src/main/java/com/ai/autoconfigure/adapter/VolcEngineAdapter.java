package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.properties.AiCustomProperties;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 火山引擎（VolcEngine / 方舟）适配器
 * <p>
 * 火山方舟 Chat Completions API 完全兼容 OpenAI 协议：
 * <ul>
 *     <li>端点: {@code POST {base-url}/chat/completions}，默认 base-url 为
 *         {@code https://ark.cn-beijing.volces.com/api/v3}；</li>
 *     <li>响应格式与 OpenAI 一致：choices[].message.content、reasoning_content、tool_calls、usage；</li>
 *     <li>鉴权: 标准 Authorization: Bearer {apiKey}。</li>
 * </ul>
 * </p>
 * <p>
 * 思考模式（结合火山方舟官方文档）：
 * <ul>
 *     <li>思考参数: {@code thinking: {"type": "enabled"/"disabled"/"auto"}}（请求体顶层字段，
 *         非 reasoning_effort）；</li>
 *     <li>不支持 {@code reasoning_effort}，本适配器使用 thinking.type 而非 reasoning_effort；</li>
 *     <li>thinking.type=disabled 时显式发送关闭（火山方舟深度思考模型默认自动开启，关闭必须显式设置）；</li>
 *     <li>非思考模型（如普通 doubao 系列）不发送 thinking 字段，零影响；</li>
 *     <li>业务方通过 custom-params / extraParams 显式传入 thinking 时不覆盖（同名键以业务方传入为准）。</li>
 * </ul>
 * </p>
 * <p>
 * Embedding：旧版文本向量化模型（doubao-embedding-text-*）兼容 OpenAI /embeddings 协议，
 * 可直接复用 {@code OpenAiEmbeddingAdapter}；多模态向量化模型（doubao-embedding-vision）不兼容 OpenAI 协议，
 * 需使用方舟 SDK，本库不做内置支持。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class VolcEngineAdapter extends OpenAiAdapter {

    private static final String DEFAULT_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3";

    @Override
    public String getProviderName() {
        return "volcengine";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        String base = props.getBaseUrl();
        if (base == null || base.isEmpty()) {
            base = DEFAULT_BASE_URL;
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/chat/completions";
    }

    /**
     * 火山方舟思考模型不支持 temperature / presence_penalty / frequency_penalty（设置无效）。
     * <p>统一跳过 temperature，由 applyThinking 单独控制 thinking 开关。</p>
     */
    @Override
    protected void applyModelParams(Map<String, Object> body, ChatRequest request, AiCustomProperties props,
                                    String model, Integer maxTokens, Double temperature) {
        boolean explicitMaxCompletion = hasParam(props, request, "max_completion_tokens");
        if (isReasoningModel(model, props) || explicitMaxCompletion) {
            if (maxTokens != null && !explicitMaxCompletion) {
                body.put("max_completion_tokens", maxTokens);
            }
            // 推理模型跳过 temperature
        } else {
            if (maxTokens != null) {
                body.put("max_tokens", maxTokens);
            }
            // 火山方舟所有模型均不支持 temperature，统一不发送（非思考模型使用服务端默认值 1.0）
        }
    }

    /**
     * 按火山方舟官方文档应用思考参数：
     * <ul>
     *     <li>thinking.enable=false（显式关闭）→ {@code {"thinking":{"type":"disabled"}}}；</li>
     *     <li>thinking.enable=true → {@code {"thinking":{"type":"enabled"}}}；</li>
     *     <li>thinking.enable 未配置 → 不发送任何 thinking 参数（普通模型零影响）；</li>
     *     <li>业务方通过 custom-params / extraParams 显式传入 thinking 时不覆盖。</li>
     * </ul>
     * <p>
     * 注意：火山方舟不响应 {@code reasoning_effort} 字段，思考强度由模型自动决定。
     * 若业务方已在 custom-params 中传入 thinking，优先尊重业务方配置。
     * </p>
     */
    @Override
    public void applyThinking(Map<String, Object> body, ChatRequest request, AiCustomProperties props) {
        Boolean enable = resolveThinkingEnable(request, props);
        if (Boolean.FALSE.equals(enable)) {
            // 显式关闭：必须发送 disabled，火山方舟深度思考模型默认开启，不发送则自动思考
            applyDisabled(body);
        } else if (Boolean.TRUE.equals(enable)) {
            // 显式开启
            applyEnabled(body);
        }
        // enable == null 时不发送任何 thinking 字段（普通模型零影响）
    }

    /** 发送 {@code {"thinking":{"type":"enabled"}}}（业务方显式传入 thinking 时不覆盖） */
    private void applyEnabled(Map<String, Object> body) {
        if (!body.containsKey("thinking")) {
            Map<String, Object> thinking = new HashMap<>();
            thinking.put("type", "enabled");
            body.put("thinking", thinking);
        }
    }

    /** 发送 {@code {"thinking":{"type":"disabled"}}}（业务方显式传入 thinking 时不覆盖） */
    private void applyDisabled(Map<String, Object> body) {
        if (!body.containsKey("thinking")) {
            Map<String, Object> thinking = new HashMap<>();
            thinking.put("type", "disabled");
            body.put("thinking", thinking);
        }
    }
}
