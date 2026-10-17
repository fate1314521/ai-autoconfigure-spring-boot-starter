package com.ai.autoconfigure.exception;

/**
 * AI 连接异常
 * <p>
 * 表示连接 AI 服务失败、网络超时等连接类错误。
 * 此类异常会触发重试机制（如果启用了重试）。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiConnectException extends AiException {

    public AiConnectException(String message) {
        super("AI_CONNECT_ERROR", message);
    }

    public AiConnectException(String message, Throwable cause) {
        super("AI_CONNECT_ERROR", message, cause);
    }
}
