package com.ai.autoconfigure.security;

/**
 * AI 安全异常
 * <p>
 * 当请求触发安全策略（如越狱/提示注入拦截）时抛出。
 * 属于业务异常，不参与重试。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiSecurityException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public AiSecurityException(String message) {
        super(message);
    }

    public AiSecurityException(String message, Throwable cause) {
        super(message, cause);
    }
}
