package com.ai.autoconfigure.properties;

/**
 * 重试配置属性
 * <p>
 * 仅对网络类异常（连接失败、超时）进行重试，业务错误（鉴权失败、限流）不重试。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class RetryProperties {

    /** 是否启用重试，默认 false */
    private boolean enable = false;

    /** 最大重试次数，默认 3 */
    private int maxAttempts = 3;

    /** 重试间隔毫秒，默认 1000 */
    private int backoffDelay = 1000;

    public boolean isEnable() {
        return enable;
    }

    public void setEnable(boolean enable) {
        this.enable = enable;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public int getBackoffDelay() {
        return backoffDelay;
    }

    public void setBackoffDelay(int backoffDelay) {
        this.backoffDelay = backoffDelay;
    }
}
