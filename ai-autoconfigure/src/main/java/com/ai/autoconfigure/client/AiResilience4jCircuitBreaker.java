package com.ai.autoconfigure.client;

import com.ai.autoconfigure.exception.AiConnectException;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.CircuitBreakerProperties;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;

import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Resilience4j 熔断器包装（独立类隔离 optional 依赖）
 * <p>
 * 仅本类允许引用 resilience4j 类：业务方未引入该依赖时，只要不调用
 * {@link #create(AiCustomProperties)}，本类不会被类加载，主流程零影响。
 * 熔断仅在 chat 同步链路生效（{@code DefaultAiClient#executeWithRetry} 外层包裹）：
 * 熔断打开时请求直接快速失败，不再进入重试，防止 AI 服务雪崩时请求堆积。
 * </p>
 * <p>
 * 失败计数只统计网络类异常（{@link AiConnectException}），
 * 业务错误（鉴权失败、限流、参数错误）不计入熔断判定。
 * </p>
 *
 * @author ai-autoconfigure
 */
final class AiResilience4jCircuitBreaker {

    private AiResilience4jCircuitBreaker() {
        // 工具类禁止实例化
    }

    /**
     * 按配置创建熔断包裹函数
     *
     * @param props 全局配置（含 circuit-breaker 子配置）
     * @return 装饰函数：将调用方 Supplier 包裹上熔断语义
     */
    static Function<Supplier<ChatResponse>, ChatResponse> create(AiCustomProperties props) {
        CircuitBreakerProperties cbProps = props.getCircuitBreaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(cbProps.getFailureRateThreshold())
                .slidingWindowSize(cbProps.getSlidingWindowSize())
                .minimumNumberOfCalls(cbProps.getMinimumNumberOfCalls())
                .waitDurationInOpenState(Duration.ofMillis(cbProps.getWaitDurationInOpenState()))
                .permittedNumberOfCallsInHalfOpenState(cbProps.getPermittedNumberOfCallsInHalfOpenState())
                .recordExceptions(AiConnectException.class)
                .build();
        CircuitBreaker circuitBreaker = CircuitBreaker.of("ai-client", config);
        return call -> {
            try {
                return circuitBreaker.executeSupplier(call);
            } catch (CallNotPermittedException e) {
                // 熔断打开：快速失败，避免请求堆积拖垮调用方
                throw new AiException("AI_CIRCUIT_BREAKER_OPEN",
                        "AI 服务熔断中（失败率超过阈值 " + cbProps.getFailureRateThreshold() + "%），"
                                + "请求已被快速拒绝，请稍后重试（半开等待 "
                                + cbProps.getWaitDurationInOpenState() + "ms）");
            }
        };
    }
}
