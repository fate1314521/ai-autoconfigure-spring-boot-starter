package com.ai.autoconfigure.properties;

/**
 * 熔断配置属性（Resilience4j，可选功能）
 * <p>
 * 防止 AI 服务持续不可用时请求堆积引发雪崩：连续失败达到阈值后熔断器打开，
 * 后续请求快速失败，等待 {@code wait-duration} 后进入半开状态放行试探请求。
 * 仅对网络类异常（连接失败、超时）计为失败，业务错误（鉴权失败、限流）不计入。
 * </p>
 * <p>
 * 依赖 resilience4j（项目已声明为 optional）；启用后 classpath 缺失该依赖时启动直接报错。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class CircuitBreakerProperties {

    /** 是否启用熔断，默认 false */
    private boolean enable = false;

    /** 失败率阈值百分比（1~100），失败率超过该值时熔断器打开，默认 50 */
    private int failureRateThreshold = 50;

    /** 滑动窗口大小（按调用次数统计失败率），默认 10 */
    private int slidingWindowSize = 10;

    /** 触发熔断判定的最小调用次数（窗口内调用不足时不判定），默认 5 */
    private int minimumNumberOfCalls = 5;

    /** 熔断打开状态持续时间毫秒，超时后进入半开状态放行试探请求，默认 30000 */
    private long waitDurationInOpenState = 30000;

    /** 半开状态允许的试探调用次数，全部成功则关闭熔断器，默认 3 */
    private int permittedNumberOfCallsInHalfOpenState = 3;

    public boolean isEnable() {
        return enable;
    }

    public void setEnable(boolean enable) {
        this.enable = enable;
    }

    public int getFailureRateThreshold() {
        return failureRateThreshold;
    }

    public void setFailureRateThreshold(int failureRateThreshold) {
        this.failureRateThreshold = failureRateThreshold;
    }

    public int getSlidingWindowSize() {
        return slidingWindowSize;
    }

    public void setSlidingWindowSize(int slidingWindowSize) {
        this.slidingWindowSize = slidingWindowSize;
    }

    public int getMinimumNumberOfCalls() {
        return minimumNumberOfCalls;
    }

    public void setMinimumNumberOfCalls(int minimumNumberOfCalls) {
        this.minimumNumberOfCalls = minimumNumberOfCalls;
    }

    public long getWaitDurationInOpenState() {
        return waitDurationInOpenState;
    }

    public void setWaitDurationInOpenState(long waitDurationInOpenState) {
        this.waitDurationInOpenState = waitDurationInOpenState;
    }

    public int getPermittedNumberOfCallsInHalfOpenState() {
        return permittedNumberOfCallsInHalfOpenState;
    }

    public void setPermittedNumberOfCallsInHalfOpenState(int permittedNumberOfCallsInHalfOpenState) {
        this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState;
    }
}
