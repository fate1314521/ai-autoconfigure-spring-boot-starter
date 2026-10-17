package com.ai.autoconfigure.exception;

/**
 * AI 鉴权异常
 * <p>
 * 表示 API Key 错误、权限不足等鉴权失败场景。
 * 此类异常不会触发重试。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiAuthException extends AiException {

    public AiAuthException(String message) {
        super("AI_AUTH_ERROR", message);
    }

    public AiAuthException(String message, Throwable cause) {
        super("AI_AUTH_ERROR", message, cause);
    }
}
