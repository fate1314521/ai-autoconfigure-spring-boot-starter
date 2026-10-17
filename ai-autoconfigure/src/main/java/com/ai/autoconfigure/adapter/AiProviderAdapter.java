package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;

import java.util.Map;
import java.util.function.Consumer;

/**
 * AI 厂商适配器顶层接口
 * <p>
 * 多厂商适配器模式：每个模型厂商实现此接口，
 * 根据配置的 provider 自动选择对应适配器，新增厂商只需新增适配器实现类。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiProviderAdapter {

    /**
     * 获取厂商名称
     *
     * @return 厂商标识，如 "openai"、"deepseek"
     */
    String getProviderName();

    /**
     * 构建完整的请求端点 URL
     *
     * @param props 配置属性
     * @return 完整请求地址
     */
    String buildEndpoint(AiCustomProperties props);

    /**
     * 构建 HTTP 请求头（鉴权等）
     *
     * @param props 配置属性
     * @return 请求头 Map
     */
    Map<String, String> buildHeaders(AiCustomProperties props);

    /**
     * 构建请求体 JSON 的 Map 表示
     *
     * @param request 聊天请求
     * @param props   配置属性
     * @return 请求体键值对
     */
    Map<String, Object> buildRequestBody(ChatRequest request, AiCustomProperties props);

    /**
     * 解析同步响应 JSON 为 ChatResponse
     *
     * @param responseBody 原始响应 JSON 字符串
     * @return 解析后的 ChatResponse
     */
    ChatResponse parseResponse(String responseBody);

    /**
     * 解析 SSE 流式响应的一行数据
     * <p>
     * 每收到一行 SSE data 时调用此方法，
     * 将增量内容通过 tokenConsumer 回调输出。
     * </p>
     *
     * @param line          SSE 数据行（已去除 "data: " 前缀）
     * @param tokenConsumer 增量内容消费者
     */
    void parseStreamLine(String line, Consumer<String> tokenConsumer);

    /**
     * 应用思考模式（推理）参数到请求体
     * <p>
     * 各厂商思考参数格式不同，由实现类按需映射；
     * 仅当思考模式显式启用时才写入参数，保证普通模型请求零影响。
     * 默认实现为空（不发送任何思考参数）。
     * </p>
     *
     * @param body    请求体（可直接修改）
     * @param request 聊天请求（含 request 级 thinking 覆盖）
     * @param props   配置属性（含全局 thinking 配置）
     */
    default void applyThinking(Map<String, Object> body, ChatRequest request, AiCustomProperties props) {
        // 默认不处理，由具体厂商适配器按需覆盖
    }

    /**
     * 获取健康检查探测路径
     * <p>默认使用 OpenAI 兼容的 /models，Ollama 等实现类可覆盖</p>
     *
     * @return 健康检查相对路径
     */
    default String getHealthCheckPath() {
        return "/models";
    }
}
