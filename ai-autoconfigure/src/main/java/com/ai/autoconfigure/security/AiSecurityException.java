package com.ai.autoconfigure.security;

import com.ai.autoconfigure.exception.AiException;

/**
 * AI 安全异常
 * <p>
 * 当请求触发安全策略（如越狱/提示注入拦截）时抛出。
 * 属于业务异常，不参与重试；错误码 {@code AI_SECURITY_BLOCKED}。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiSecurityException extends AiException {

    private static final long serialVersionUID = 1L;

    /** 安全拦截错误码 */
    private static final String CODE = "AI_SECURITY_BLOCKED";

    public AiSecurityException(String message) {
        super(CODE, message);
    }

    public AiSecurityException(String message, Throwable cause) {
        super(CODE, message, cause);
    }
}
