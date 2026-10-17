package com.ai.autoconfigure.exception;

/**
 * AI 响应异常
 * <p>
 * 表示模型返回了错误码或非预期响应格式。
 * 此类异常不会触发默认重试。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiResponseException extends AiException {

    public AiResponseException(String message) {
        super("AI_RESPONSE_ERROR", message);
    }

    public AiResponseException(String message, Throwable cause) {
        super("AI_RESPONSE_ERROR", message, cause);
    }
}
