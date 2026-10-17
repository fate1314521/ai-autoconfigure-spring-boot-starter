package com.ai.autoconfigure.interceptor;

import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;

/**
 * AI 请求拦截器扩展点
 * <p>
 * 业务方可实现此接口对请求前后进行自定义处理，
 * 例如：增加自定义 header、修改 prompt、注入上下文等。
 * 实现类注册为 Spring Bean 后自动生效。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiRequestInterceptor {

    /**
     * 请求发送前回调
     * <p>可修改 request 对象，如添加系统提示、调整参数等</p>
     *
     * @param request 聊天请求（可修改）
     */
    void beforeRequest(ChatRequest request);

    /**
     * 响应返回后回调
     * <p>可记录日志、缓存结果等</p>
     *
     * @param request  聊天请求
     * @param response 聊天响应
     */
    void afterResponse(ChatRequest request, ChatResponse response);
}
