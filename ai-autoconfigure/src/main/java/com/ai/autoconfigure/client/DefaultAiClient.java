package com.ai.autoconfigure.client;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.exception.AiAuthException;
import com.ai.autoconfigure.exception.AiConnectException;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.exception.AiRateLimitException;
import com.ai.autoconfigure.exception.AiResponseException;
import com.ai.autoconfigure.interceptor.AiRequestInterceptor;
import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.ai.autoconfigure.template.AiPromptTemplate;
import com.ai.autoconfigure.util.AiLogUtils;
import com.ai.autoconfigure.vector.AiEmbeddingAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.retry.backoff.FixedBackOffPolicy;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.support.RetryTemplate;
import reactor.core.publisher.Flux;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 客户端默认实现
 * <p>
 * 基于 Apache HttpClient 5 完成 HTTP 通讯，串联以下能力：
 * <ul>
 *     <li>多厂商适配器协议构建与响应解析</li>
 *     <li>思考模式参数与自定义参数透传（extraParams / custom-params）</li>
 *     <li>预设模板对话（{param} 占位符替换）</li>
 *     <li>文本向量化（embed，需配置 embedding.model-name）</li>
 *     <li>Spring Retry 重试（仅对连接类异常重试）</li>
 *     <li>请求/响应拦截器回调、会话历史持久化（多会话隔离）</li>
 *     <li>SSE 流式对话（Flux 输出增量文本）</li>
 *     <li>启动时配置校验（api-key / base-url 必填检查）</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class DefaultAiClient implements AiClient, InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(DefaultAiClient.class);

    /** 兜底默认会话ID（未配置 spring.ai.custom.default-session-id 时使用） */
    private static final String FALLBACK_SESSION_ID = "default";

    /** 嵌入能力未启用时的错误码 */
    private static final String EMBEDDING_DISABLED = "AI_EMBEDDING_DISABLED";

    /** 连接池获取超时（毫秒）：并发超过 max-connect 时排队等待上限，超时快速失败而非按默认 3 分钟假死 */
    private static final long CONNECTION_REQUEST_TIMEOUT_MILLIS = 10000;

    private final AiProviderAdapter adapter;
    private final AiEmbeddingAdapter embeddingAdapter;
    private final AiCustomProperties properties;
    private final CloseableHttpClient httpClient;
    private final AiHistoryRepository historyRepository;
    private final List<AiRequestInterceptor> interceptors;
    private final ObjectMapper objectMapper;

    /** 已出现过的会话ID集合（并发安全），用于支持 clearAllHistory */
    private final Set<String> knownSessions = ConcurrentHashMap.newKeySet();

    /** 重试模板，未启用重试时为 null */
    private final RetryTemplate retryTemplate;

    public DefaultAiClient(AiProviderAdapter adapter,
                           AiEmbeddingAdapter embeddingAdapter,
                           AiCustomProperties properties,
                           CloseableHttpClient httpClient,
                           AiHistoryRepository historyRepository,
                           List<AiRequestInterceptor> interceptors,
                           ObjectMapper objectMapper) {
        this.adapter = adapter;
        this.embeddingAdapter = embeddingAdapter;
        this.properties = properties;
        this.httpClient = httpClient;
        this.historyRepository = historyRepository;
        this.interceptors = interceptors != null ? interceptors : Collections.emptyList();
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.retryTemplate = buildRetryTemplate(properties);
    }

    // ==================== 对话 API ====================

    @Override
    public String chat(String prompt) {
        return chat(new ChatRequest(prompt)).getContent();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        prepareRequest(request);
        long start = System.currentTimeMillis();
        ChatResponse response = executeWithRetry(request);
        response.setElapsedMillis(System.currentTimeMillis() - start);
        if (properties.isLogResponse()) {
            AiLogUtils.logResponse(adapter.buildEndpoint(properties), response, response.getElapsedMillis());
        }
        if (interceptors != null) {
            for (AiRequestInterceptor interceptor : interceptors) {
                interceptor.afterResponse(request, response);
            }
        }
        return response;
    }

    @Override
    public Flux<String> streamChat(ChatRequest request) {
        return Flux.create(sink -> {
            try {
                request.setStream(true);
                prepareRequest(request);
                long start = System.currentTimeMillis();

                String endpoint = adapter.buildEndpoint(properties);

                StringBuilder fullContent = new StringBuilder();
                try (CloseableHttpResponse httpResponse = httpClient.execute(buildHttpPost(request))) {
                    int code = httpResponse.getCode();
                    if (code >= 400) {
                        // 错误响应读取完整响应体用于异常信息，不进入流式解析
                        String errorBody = httpResponse.getEntity() != null
                                ? EntityUtils.toString(httpResponse.getEntity(), StandardCharsets.UTF_8) : "";
                        checkStatus(code, errorBody);
                    }
                    if (httpResponse.getEntity() == null) {
                        throw new AiResponseException("流式响应缺少响应体（HTTP " + code + "）");
                    }
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(httpResponse.getEntity().getContent(), StandardCharsets.UTF_8));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (sink.isCancelled()) {
                            return;
                        }
                        // SSE 协议：剥离 "data:" 前缀，"[DONE]" 表示流结束
                        if (line.startsWith("data:")) {
                            line = line.substring(5).trim();
                        }
                        if (line.isEmpty() || "[DONE]".equals(line)) {
                            continue;
                        }
                        adapter.parseStreamLine(line, delta -> {
                            fullContent.append(delta);
                            sink.next(delta);
                        });
                    }
                }

                // 持久化完整对话到历史
                String sessionId = resolveSessionId(request.getSessionId());
                historyRepository.append(sessionId, AiMessage.user(request.getPrompt()));
                historyRepository.append(sessionId, AiMessage.assistant(fullContent.toString()));

                if (properties.isLogResponse()) {
                    log.info("[AI-STREAM] endpoint={}, elapsed={}ms, contentLength={}",
                            endpoint, System.currentTimeMillis() - start, fullContent.length());
                }
                sink.complete();
            } catch (Exception e) {
                sink.error(e instanceof AiException ? e : new AiConnectException("流式对话失败: " + e.getMessage(), e));
            }
        });
    }

    // ==================== 模板对话 API ====================

    @Override
    public String chatWithTemplate(String templateName, Map<String, Object> params) {
        return chat(buildTemplatedRequest(null, templateName, params)).getContent();
    }

    @Override
    public String chatWithTemplate(String sessionId, String templateName, Map<String, Object> params) {
        return chat(buildTemplatedRequest(sessionId, templateName, params)).getContent();
    }

    @Override
    public Flux<String> streamChatWithTemplate(String templateName, Map<String, Object> params) {
        return streamChat(buildTemplatedRequest(null, templateName, params));
    }

    // ==================== 向量嵌入 API ====================

    @Override
    public float[] embed(String text) {
        List<float[]> vectors = embed(Collections.singletonList(text));
        return vectors.isEmpty() ? new float[0] : vectors.get(0);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (embeddingAdapter == null) {
            throw new AiException(EMBEDDING_DISABLED,
                    "向量嵌入未启用：请配置 spring.ai.custom.embedding.model-name"
                            + "（注意 provider=deepseek 时官方未提供嵌入接口，如需嵌入请注册 AiEmbeddingAdapter Bean 对接兼容服务）");
        }
        if (texts == null || texts.isEmpty()) {
            return Collections.emptyList();
        }
        // 与 chat 一致: 网络连接类失败按重试配置重试，业务错误不重试
        if (retryTemplate == null) {
            return doEmbed(texts);
        }
        return retryTemplate.execute(context -> doEmbed(texts));
    }

    /**
     * 执行一次同步嵌入请求
     */
    private List<float[]> doEmbed(List<String> texts) {
        String endpoint = embeddingAdapter.buildEndpoint(properties);
        try {
            HttpPost httpPost = new HttpPost(endpoint);
            embeddingAdapter.buildHeaders(properties).forEach(httpPost::addHeader);
            String json = objectMapper.writeValueAsString(embeddingAdapter.buildRequestBody(texts, properties));
            httpPost.setEntity(new StringEntity(json, ContentType.APPLICATION_JSON));
            httpPost.setConfig(buildRequestConfig());

            try (CloseableHttpResponse httpResponse = httpClient.execute(httpPost)) {
                String body = EntityUtils.toString(httpResponse.getEntity(), StandardCharsets.UTF_8);
                checkStatus(httpResponse.getCode(), body);
                List<float[]> vectors = embeddingAdapter.parseEmbeddings(body);
                if (vectors.size() != texts.size()) {
                    throw new AiResponseException("嵌入响应数量与输入不一致: 期望 " + texts.size() + "，实际 " + vectors.size());
                }
                return vectors;
            }
        } catch (AiException e) {
            throw e;
        } catch (Exception e) {
            throw new AiConnectException("文本向量化请求失败: " + e.getMessage(), e);
        }
    }

    // ==================== 会话历史 API ====================

    @Override
    public List<AiMessage> getHistory(String sessionId) {
        // 返回副本，避免调用方修改内部/共享存储的列表
        return new ArrayList<>(historyRepository.getHistory(resolveSessionId(sessionId)));
    }

    @Override
    public void clearHistory(String sessionId) {
        historyRepository.clear(resolveSessionId(sessionId));
    }

    @Override
    public void clearAllHistory() {
        for (String sessionId : knownSessions) {
            historyRepository.clear(sessionId);
        }
        knownSessions.clear();
    }

    // ==================== 内部实现 ====================

    /**
     * 请求前置处理：拦截器回调、加载历史、记录会话ID、打印请求日志（受 log-request 开关控制）
     */
    private void prepareRequest(ChatRequest request) {
        if (interceptors != null) {
            for (AiRequestInterceptor interceptor : interceptors) {
                interceptor.beforeRequest(request);
            }
        }
        String sessionId = resolveSessionId(request.getSessionId());
        knownSessions.add(sessionId);
        // 请求未显式携带历史时，从持久化仓库加载
        if (request.getHistory().isEmpty()) {
            request.getHistory().addAll(historyRepository.getHistory(sessionId));
        }
        if (properties.isLogRequest()) {
            AiLogUtils.logRequest(adapter.buildEndpoint(properties), adapter.getProviderName(), request, properties.getApiKey());
        }
    }

    /**
     * 带重试的执行入口：仅对 AiConnectException（网络类异常）重试，业务错误不重试
     */
    private ChatResponse executeWithRetry(ChatRequest request) {
        if (retryTemplate == null) {
            return doChat(request);
        }
        return retryTemplate.execute(context -> doChat(request));
    }

    /**
     * 执行一次同步 HTTP 对话请求
     */
    private ChatResponse doChat(ChatRequest request) {
        String endpoint = adapter.buildEndpoint(properties);
        try (CloseableHttpResponse httpResponse = httpClient.execute(buildHttpPost(request))) {
            String body = EntityUtils.toString(httpResponse.getEntity(), StandardCharsets.UTF_8);
            checkStatus(httpResponse.getCode(), body);
            ChatResponse response = adapter.parseResponse(body);
            if (response.getContent() == null) {
                response.setContent("");
            }
            persistHistory(request, response);
            return response;
        } catch (AiException e) {
            throw e;
        } catch (Exception e) {
            // IOException 等底层异常统一归为连接异常（可重试）
            throw new AiConnectException("连接AI服务失败: " + e.getMessage(), e);
        }
    }

    /**
     * 构建 HttpPost 请求：适配器协议体 + 自定义参数透传 + 思考模式参数 + 超时配置
     */
    private HttpPost buildHttpPost(ChatRequest request) {
        try {
            HttpPost httpPost = new HttpPost(adapter.buildEndpoint(properties));
            adapter.buildHeaders(properties).forEach(httpPost::addHeader);
            Map<String, Object> body = adapter.buildRequestBody(request, properties);
            applyCustomParams(body, request);
            adapter.applyThinking(body, request, properties);
            String json = objectMapper.writeValueAsString(body);
            httpPost.setEntity(new StringEntity(json, ContentType.APPLICATION_JSON));
            httpPost.setConfig(buildRequestConfig());
            return httpPost;
        } catch (AiException e) {
            throw e;
        } catch (Exception e) {
            throw new AiResponseException("构建请求失败: " + e.getMessage(), e);
        }
    }

    /**
     * 合并自定义参数到请求体顶层：全局 custom-params 先合并，请求级 extraParams 后合并（同名键覆盖）
     */
    private void applyCustomParams(Map<String, Object> body, ChatRequest request) {
        if (properties.getCustomParams() != null && !properties.getCustomParams().isEmpty()) {
            body.putAll(properties.getCustomParams());
        }
        if (request.getExtraParams() != null && !request.getExtraParams().isEmpty()) {
            body.putAll(request.getExtraParams());
        }
    }

    /**
     * 构建请求级超时/代理配置
     * <p>
     * 超时三层体系：
     * <ul>
     *     <li>connectTimeout：建立 TCP 连接超时（timeout 配置）；</li>
     *     <li>responseTimeout：等待响应超时（timeout 配置；流式下为相邻数据包最大间隔，持续输出不会误断）；</li>
     *     <li>connectionRequestTimeout：从连接池获取连接的排队超时（固定 10 秒）——
     *         必须在请求级显式设置，否则并发超过 max-connect 池耗尽时按 HttpClient5 默认排队
     *         3 分钟才失败，生产上表现为请求假死（请求级存在 config 时客户端默认值的回退不可靠）。</li>
     * </ul>
     * </p>
     */
    private org.apache.hc.client5.http.config.RequestConfig buildRequestConfig() {
        org.apache.hc.client5.http.config.RequestConfig.Builder config =
                org.apache.hc.client5.http.config.RequestConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(properties.getTimeout()))
                        .setResponseTimeout(Timeout.ofMilliseconds(properties.getTimeout()))
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(CONNECTION_REQUEST_TIMEOUT_MILLIS));
        if (properties.getProxy() != null
                && properties.getProxy().getHost() != null && properties.getProxy().getPort() != null) {
            config.setProxy(new org.apache.hc.core5.http.HttpHost(
                    properties.getProxy().getHost(), properties.getProxy().getPort()));
        }
        return config.build();
    }

    /**
     * 根据模板名构建聊天请求：占位符替换 + 会话绑定
     */
    private ChatRequest buildTemplatedRequest(String sessionId, String templateName, Map<String, Object> params) {
        String template = properties.getTemplates() != null ? properties.getTemplates().get(templateName) : null;
        if (template == null || template.isEmpty()) {
            throw new AiException("AI_TEMPLATE_NOT_FOUND", "未找到消息模板: " + templateName
                    + "，请在 spring.ai.custom.templates 中配置");
        }
        ChatRequest request = new ChatRequest(AiPromptTemplate.render(template, params));
        if (sessionId != null && !sessionId.isEmpty()) {
            request.setSessionId(sessionId);
        }
        return request;
    }

    /**
     * 校验 HTTP 状态码并映射为对应的业务异常（携带错误响应体片段，便于排查）
     */
    private void checkStatus(int status, String responseBody) {
        String detail = summarizeErrorBody(responseBody);
        if (status == 401 || status == 403) {
            throw new AiAuthException("鉴权失败，请检查 api-key 是否正确（HTTP " + status + "）" + detail);
        }
        if (status == 429) {
            throw new AiRateLimitException("模型服务限流，请稍后重试（HTTP 429）" + detail);
        }
        if (status >= 400) {
            throw new AiResponseException("模型服务返回错误码: HTTP " + status + detail);
        }
    }

    /**
     * 摘要错误响应体（截断至 500 字符），避免异常信息过长
     */
    private String summarizeErrorBody(String responseBody) {
        if (responseBody == null || responseBody.isEmpty()) {
            return "";
        }
        String snippet = responseBody.replaceAll("\\s+", " ").trim();
        if (snippet.length() > 500) {
            snippet = snippet.substring(0, 500) + "...(截断)";
        }
        return "，响应: " + snippet;
    }

    /**
     * 持久化本轮对话（用户消息 + 助手回复）
     */
    private void persistHistory(ChatRequest request, ChatResponse response) {
        try {
            String sessionId = resolveSessionId(request.getSessionId());
            historyRepository.append(sessionId, AiMessage.user(request.getPrompt()));
            historyRepository.append(sessionId, AiMessage.assistant(response.getContent()));
        } catch (Exception e) {
            log.warn("会话历史持久化失败: {}", e.getMessage());
        }
    }

    /**
     * 解析会话ID：显式指定 > 配置的 default-session-id > 兜底 default
     */
    private String resolveSessionId(String sessionId) {
        if (sessionId != null && !sessionId.isEmpty()) {
            return sessionId;
        }
        if (properties.getDefaultSessionId() != null && !properties.getDefaultSessionId().isEmpty()) {
            return properties.getDefaultSessionId();
        }
        return FALLBACK_SESSION_ID;
    }

    /**
     * 根据配置构建重试模板：只重试 AiConnectException，固定间隔退避
     */
    private RetryTemplate buildRetryTemplate(AiCustomProperties props) {
        if (props.getRetry() == null || !props.getRetry().isEnable()) {
            return null;
        }
        Map<Class<? extends Throwable>, Boolean> retryableExceptions = new HashMap<>();
        retryableExceptions.put(AiConnectException.class, true);
        SimpleRetryPolicy policy = new SimpleRetryPolicy(
                props.getRetry().getMaxAttempts(), retryableExceptions, true, false);
        FixedBackOffPolicy backOffPolicy = new FixedBackOffPolicy();
        backOffPolicy.setBackOffPeriod(props.getRetry().getBackoffDelay());
        RetryTemplate template = new RetryTemplate();
        template.setRetryPolicy(policy);
        template.setBackOffPolicy(backOffPolicy);
        return template;
    }

    /**
     * 启动时配置校验：
     * <ul>
     *     <li>api-key：除 ollama 外必填；</li>
     *     <li>base-url：ollama 未配置时回退默认地址，其余必填；</li>
     *     <li>参数合法性：timeout / max-connect / max-tokens 必须为正数，temperature 取值 0~2。</li>
     * </ul>
     */
    @Override
    public void afterPropertiesSet() {
        String provider = properties.getProvider() == null ? "openai" : properties.getProvider().toLowerCase().trim();
        boolean isOllama = "ollama".equals(provider);
        if (!isOllama && (properties.getApiKey() == null || properties.getApiKey().trim().isEmpty())) {
            throw new IllegalStateException(String.format(
                    "[spring.ai.custom] 配置校验失败: provider=%s 时 api-key 必填，请在 application.yml 中配置 spring.ai.custom.api-key", provider));
        }
        if (properties.getBaseUrl() == null || properties.getBaseUrl().trim().isEmpty()) {
            if (isOllama) {
                properties.setBaseUrl("http://localhost:11434");
                log.info("[spring.ai.custom] base-url 未配置，ollama 已使用默认地址: http://localhost:11434");
            } else {
                throw new IllegalStateException(String.format(
                        "[spring.ai.custom] 配置校验失败: provider=%s 时 base-url 必填，请在 application.yml 中配置 spring.ai.custom.base-url", provider));
            }
        }
        validateRange("timeout", properties.getTimeout(), 1);
        validateRange("max-connect", properties.getMaxConnect(), 1);
        validateRange("max-tokens", properties.getMaxTokens(), 1);
        if (properties.getTemperature() < 0 || properties.getTemperature() > 2) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: temperature 取值范围 0~2，当前: "
                    + properties.getTemperature());
        }
        if (properties.getRetry() != null && properties.getRetry().isEnable()
                && properties.getRetry().getMaxAttempts() < 1) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: retry.max-attempts 必须 >= 1");
        }
        if (embeddingAdapter != null) {
            log.info("[AI] 向量嵌入已启用: embedding-model={}, endpoint={}",
                    properties.getEmbedding().getModelName(), embeddingAdapter.buildEndpoint(properties));
        }
        log.info("[AI] 客户端初始化完成: provider={}, model={}, endpoint={}",
                adapter.getProviderName(), properties.getModelName(), adapter.buildEndpoint(properties));
    }

    /**
     * 校验整型配置项必须 >= min
     */
    private void validateRange(String name, int value, int min) {
        if (value < min) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: " + name + " 必须 >= " + min + "，当前: " + value);
        }
    }
}
