package com.ai.autoconfigure.util;

import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AI 请求/响应日志工具类
 * <p>
 * 提供可配置的请求和响应日志打印能力，
 * 敏感信息（api-key）脱敏输出。
 * </p>
 *
 * @author ai-autoconfigure
 */
public final class AiLogUtils {

    private static final Logger log = LoggerFactory.getLogger(AiLogUtils.class);

    private AiLogUtils() {
        // 工具类禁止实例化
    }

    /**
     * 打印请求日志
     * <p>是否打印由 spring.ai.custom.log-request 配置开关统一控制（调用方判断），api-key 脱敏输出</p>
     *
     * @param endpoint  请求地址
     * @param provider  厂商名称
     * @param request   聊天请求
     * @param apiKey    API Key（脱敏输出）
     */
    public static void logRequest(String endpoint, String provider, ChatRequest request, String apiKey) {
        log.info("[AI-REQ] endpoint={}, provider={}, model={}, prompt={}, sessionId={}, apiKey={}",
                endpoint, provider,
                request.getModelName() != null ? request.getModelName() : "default",
                request.getPrompt(),
                request.getSessionId(),
                maskApiKey(apiKey));
    }

    /**
     * 打印响应日志
     * <p>是否打印由 spring.ai.custom.log-response 配置开关统一控制（调用方判断）</p>
     *
     * @param endpoint  请求地址
     * @param response  聊天响应
     * @param elapsedMs 耗时毫秒
     */
    public static void logResponse(String endpoint, ChatResponse response, Long elapsedMs) {
        log.info("[AI-RES] endpoint={}, model={}, elapsed={}ms, totalTokens={}, contentLength={}",
                endpoint, response.getModel(), elapsedMs,
                response.getTotalTokens(),
                response.getContent() != null ? response.getContent().length() : 0);
    }

    /**
     * API Key 脱敏：只显示前4位和后4位
     *
     * @param apiKey 原始 API Key
     * @return 脱敏后的字符串
     */
    public static String maskApiKey(String apiKey) {
        if (apiKey == null || apiKey.length() <= 8) {
            return "****";
        }
        return apiKey.substring(0, 4) + "****" + apiKey.substring(apiKey.length() - 4);
    }
}
