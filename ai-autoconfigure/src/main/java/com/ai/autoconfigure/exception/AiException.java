package com.ai.autoconfigure.exception;

/**
 * AI 业务异常基类
 * <p>
 * 所有 AI 相关异常的顶层父类，携带错误编码和消息，方便业务统一捕获处理。
 * </p>
 * <pre>
 * try {
 *     aiClient.chat("hello");
 * } catch (AiAuthException e) {
 *     // 鉴权失败处理
 * } catch (AiRateLimitException e) {
 *     // 限流处理
 * } catch (AiException e) {
 *     // 通用AI异常处理
 * }
 * </pre>
 *
 * @author ai-autoconfigure
 */
public class AiException extends RuntimeException {

    /** 异常错误编码 */
    private final String code;

    /** 异常消息 */
    private final String message;

    public AiException(String code, String message) {
        super(message);
        this.code = code;
        this.message = message;
    }

    public AiException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.message = message;
    }

    /**
     * 获取错误编码
     *
     * @return 错误编码
     */
    public String getCode() {
        return code;
    }

    /**
     * 获取错误消息
     *
     * @return 错误消息
     */
    @Override
    public String getMessage() {
        return "[" + code + "] " + message;
    }
}
