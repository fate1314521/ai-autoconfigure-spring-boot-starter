package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.properties.AiCustomProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * 通义千问（Qwen）适配器
 * <p>
 * 阿里云通义千问兼容 OpenAI API 协议，端点: {base-url}/chat/completions
 * 默认 base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
 * </p>
 * <p>
 * 思考模式（结合 DashScope 官方文档）：
 * <ul>
 *     <li>思考开关: {@code enable_thinking}（请求体顶层参数，混合思考模型 qwen3 系列等支持）；
 *         混合思考模型必须显式设置该参数，故显式 true/false 均发送，未配置时不发送；</li>
 *     <li>思考强度: {@code reasoning_effort}（DashScope 支持）；</li>
 *     <li>注意: enable_thinking=true 需配合流式输出（stream=true），非流式请求思考内容无法增量返回；
 *         官方对思考模型非流式调用直接报错（parameter.enable_thinking only support stream call），
 *         本适配器检测到该组合时强制抛出异常，阻止无效请求。</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class QwenAdapter extends OpenAiAdapter {

    private static final Logger log = LoggerFactory.getLogger(QwenAdapter.class);

    @Override
    public String getProviderName() {
        return "qwen";
    }

    @Override
    public String buildEndpoint(AiCustomProperties props) {
        String base = props.getBaseUrl();
        if (base == null || base.isEmpty()) {
            base = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/chat/completions";
    }

    /**
     * 按 DashScope 官方文档应用思考参数：
     * enable_thinking 显式 true/false 均发送（混合思考模型必须显式设置），
     * 未配置时不发送（保证普通模型零影响）；enable=true 且配置 level 时附加 reasoning_effort。
     */
    @Override
    public void applyThinking(Map<String, Object> body, ChatRequest request, AiCustomProperties props) {
        Boolean enable = resolveThinkingEnable(request, props);
        if (enable != null) {
            // 业务方通过 custom-params / extraParams 显式传入时不覆盖（同名键以业务方传入为准）
            if (!body.containsKey("enable_thinking")) {
                body.put("enable_thinking", enable);
            }
            if (Boolean.TRUE.equals(enable) && props.getThinking() != null
                    && props.getThinking().getLevel() != null && !props.getThinking().getLevel().isEmpty()
                    && !body.containsKey("reasoning_effort")) {
                body.put("reasoning_effort", props.getThinking().getLevel());
            }
        }
        // 官方约束: enable_thinking=true 仅支持流式调用（stream=true），非流式直接报 400
        // 业务方可能已通过自定义参数覆盖开关，以最终请求体实际生效的 enable_thinking 为准判断
        if (Boolean.TRUE.equals(body.get("enable_thinking")) && Boolean.FALSE.equals(body.get("stream"))) {
            throw new AiException("AI_STREAM_REQUIRED_FOR_THINKING",
                "Qwen 混合思考模型要求开启流式调用（stream=true）。"
                + "请设置 spring.ai.custom.stream.enable=true 或在 ChatRequest 中显式指定 stream=true");
        }
    }
}
