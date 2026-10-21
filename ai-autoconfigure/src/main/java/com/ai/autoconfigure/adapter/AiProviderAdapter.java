package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.model.StreamToolCallAccumulator;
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
     * 解析 SSE 流式响应的一行数据（含 reasoning_content 捕获）
     * <p>
     * OpenAI 兼容流式响应中 delta.reasoning_content 字段携带推理过程增量，
     * 此重载允许调用方同时收集 content 和 reasoning_content。
     * 默认实现委托给 {@link #parseStreamLine(String, Consumer)}，子类可按需覆盖。
     * </p>
     *
     * @param line                  SSE 数据行（已去除 "data: " 前缀）
     * @param tokenConsumer         文本增量消费者
     * @param reasoningContentConsumer 推理过程增量消费者（可为 null，忽略该字段）
     */
    default void parseStreamLine(String line, Consumer<String> tokenConsumer,
                                 Consumer<String> reasoningContentConsumer) {
        parseStreamLine(line, tokenConsumer);
    }

    /**
     * 从一行 SSE data 中提取流式工具调用（tool_calls）增量并聚合到 accumulator。
     * <p>
     * 流式工具调用（DeepSeek / Qwen 思考+工具调用场景）中，tool_calls 的
     * {@code function.name} 首次 chunk 返回、{@code function.arguments} 以 JSON 片段
     * 分块增量返回，需按 {@code index} 合并后才能得到完整调用参数。
     * 默认实现为空（不解析），OpenAI 兼容适配器（含 DeepSeek / Qwen）覆盖此方法。
     * </p>
     *
     * @param line        SSE 数据行（已去除 "data: " 前缀）
     * @param accumulator 工具调用增量聚合器（流式过程中持续累计，供结束后 resolve()）
     */
    default void parseStreamToolCalls(String line, StreamToolCallAccumulator accumulator) {
        // 默认不解析，由 OpenAI 兼容适配器覆盖
    }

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
