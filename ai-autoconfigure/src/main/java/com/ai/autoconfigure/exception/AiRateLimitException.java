package com.ai.autoconfigure.exception;

/**
 * AI 限流异常
 * <p>
 * 表示模型服务限流（Rate Limit）场景，如请求频率过高。
 * 此类异常不会触发默认重试，业务方可根据场景自行处理。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiRateLimitException extends AiException {

    public AiRateLimitException(String message) {
        super("AI_RATE_LIMIT", message);
    }

    public AiRateLimitException(String message, Throwable cause) {
        super("AI_RATE_LIMIT", message, cause);
    }
}
