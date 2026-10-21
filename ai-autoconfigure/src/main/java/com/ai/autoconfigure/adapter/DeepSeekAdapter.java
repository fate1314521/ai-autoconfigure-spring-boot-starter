package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.properties.AiCustomProperties;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DeepSeek 适配器
 * <p>
 * DeepSeek 兼容 OpenAI API 协议，端点: {base-url}/chat/completions
 * 默认 base-url: https://api.deepseek.com（官方文档）
 * </p>
 * <p>
 * 思考模式（结合 DeepSeek 官方文档 api-docs.deepseek.com）：
 * <ul>
 *     <li>思考开关: {@code "thinking": {"type": "enabled"/"disabled"}}（默认 enabled）；</li>
 *     <li>思考强度: {@code reasoning_effort}，官方取值 high / max（默认 high），
 *         服务端兼容映射 low/medium→high、xhigh→max，thinking.level 原样透传即可；
 *         level=none 不在官方取值内，按语义映射为关闭思考模式（thinking.type=disabled）；</li>
 *     <li>{@code max_tokens} 官方仍有效（与 OpenAI 不同，无需 max_completion_tokens）；</li>
 *     <li>思考模式下不支持 {@code temperature}、{@code presence_penalty}、
 *         {@code frequency_penalty} 参数（设置不会报错，但也不生效）；</li>
 *     <li>工具调用场景下必须完整回传 {@code reasoning_content} 给 API，否则返回 400。</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class DeepSeekAdapter extends OpenAiAdapter {

    @Override
    public String getProviderName() {
        return "deepseek";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        String base = props.getBaseUrl();
        if (base == null || base.isEmpty()) {
            base = "https://api.deepseek.com";
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/chat/completions";
    }

    /**
     * DeepSeek 思考模式不支持 {@code temperature}、{@code presence_penalty}、
     * {@code frequency_penalty}（官方文档：设置不会报错，但也不生效）。
     * <p>覆盖父类以跳过 temperature，避免向接口传递无效参数。</p>
     */
    @Override
    protected void applyModelParams(Map<String, Object> body, ChatRequest request, AiCustomProperties props,
                                    String model, Integer maxTokens, Double temperature) {
        // DeepSeek 官方：思考模式下 temperature 无效，非思考模式下 max_tokens 仍有效
        // 统一跳过 temperature（由 applyThinking 单独控制 thinking 开关）
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        // temperature 在 DeepSeek 所有场景下均不发送（思考模式不支持，非思考模式有默认值）
    }

    /**
     * 按 DeepSeek 官方文档应用思考参数：
     * <ul>
     *     <li>thinking.enable=false（显式关闭）→ {@code {"thinking":{"type":"disabled"}}}
     *         （默认 enabled，关闭必须显式发送）；</li>
     *     <li>thinking.enable=true 且配置 level → {@code reasoning_effort=<level>}
     *         （官方取值 high/max，服务端兼容映射 low/medium→high、xhigh→max；level=none
     *         不在官方取值内，映射为 {@code thinking.type=disabled}）；</li>
     *     <li>thinking.enable=true 无 level → {@code {"thinking":{"type":"enabled"}}}；</li>
     *     <li>未配置思考（enable 为 null）→ 仅当配置了 level 时发送 reasoning_effort，
     *         否则不发送任何思考参数（兼容旧模型）；</li>
     *     <li>业务方通过 custom-params / extraParams 显式传入同名参数时不覆盖（以业务方传入为准）。</li>
     * </ul>
     */
    @Override
    public void applyThinking(Map<String, Object> body, ChatRequest request, AiCustomProperties props) {
        Boolean enable = resolveThinkingEnable(request, props);
        String level = props.getThinking() != null ? props.getThinking().getLevel() : null;
        if (Boolean.FALSE.equals(enable)) {
            applyDisabled(body);
        } else if (Boolean.TRUE.equals(enable)) {
            if (level != null && !level.isEmpty()) {
                applyLevel(body, level);
            } else {
                applyEnabled(body);
            }
        } else if (level != null && !level.isEmpty()) {
            // 仅配置 level：reasoning_effort 本身即可控制思考开关与强度
            applyLevel(body, level);
        }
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

    /**
     * 应用思考强度等级（官方 reasoning_effort 取值 high / max，默认 high；
     * 服务端兼容映射 low/medium→high、xhigh→max，level 原样透传）。
     * none 不在官方取值内，按语义映射为关闭思考模式（thinking.type=disabled）。
     */
    private void applyLevel(Map<String, Object> body, String level) {
        if ("none".equalsIgnoreCase(level.trim())) {
            applyDisabled(body);
            return;
        }
        if (!body.containsKey("reasoning_effort")) {
            body.put("reasoning_effort", level);
        }
    }
}
