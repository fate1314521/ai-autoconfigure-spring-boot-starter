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
import com.ai.autoconfigure.model.MessageRole;
import com.ai.autoconfigure.model.StreamEvent;
import com.ai.autoconfigure.model.StreamToolCallAccumulator;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.CircuitBreakerProperties;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.ai.autoconfigure.security.AiSecurityService;
import com.ai.autoconfigure.template.AiPromptTemplateRegistry;
import com.ai.autoconfigure.template.PromptTemplate;
import com.ai.autoconfigure.util.AiLogUtils;
import com.ai.autoconfigure.util.AiTokenCounter;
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
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.util.ClassUtils;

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

    /** 嵌入能力未启用时的错误码 */
    private static final String EMBEDDING_DISABLED = "AI_EMBEDDING_DISABLED";

    /** Resilience4j 熔断器类名（optional 依赖存在性探测） */
    private static final String CIRCUIT_BREAKER_CLASS = "io.github.resilience4j.circuitbreaker.CircuitBreaker";

    private final AiProviderAdapter adapter;
    private final AiEmbeddingAdapter embeddingAdapter;
    private final AiCustomProperties properties;
    private final CloseableHttpClient httpClient;
    private final AiHistoryRepository historyRepository;
    private final List<AiRequestInterceptor> interceptors;
    private final ObjectMapper objectMapper;
    private final AiPromptTemplateRegistry templateRegistry;
    private final AiSecurityService securityService;

    /** 已出现过的会话ID集合（并发安全），用于支持 clearAllHistory */
    private final Set<String> knownSessions = ConcurrentHashMap.newKeySet();

    /** 重试模板，未启用重试时为 null */
    private final RetryTemplate retryTemplate;

    /**
     * 熔断装饰函数（可选）：包裹调用 Supplier，熔断打开时快速失败。
     * 未启用熔断时为恒等函数；resilience4j 依赖隔离在 {@link AiResilience4jCircuitBreaker}，
     * 业务方不引入该依赖时本类不引用其任何类，主流程零影响。
     */
    private final Function<Supplier<ChatResponse>, ChatResponse> circuitBreakerDecorator;

    public DefaultAiClient(AiProviderAdapter adapter,
                           AiEmbeddingAdapter embeddingAdapter,
                           AiCustomProperties properties,
                           CloseableHttpClient httpClient,
                           AiHistoryRepository historyRepository,
                           List<AiRequestInterceptor> interceptors,
                           ObjectMapper objectMapper,
                           AiPromptTemplateRegistry templateRegistry,
                           AiSecurityService securityService) {
        this.adapter = adapter;
        this.embeddingAdapter = embeddingAdapter;
        this.properties = properties;
        this.httpClient = httpClient;
        this.historyRepository = historyRepository;
        this.interceptors = interceptors != null ? interceptors : Collections.emptyList();
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.templateRegistry = templateRegistry != null ? templateRegistry : new AiPromptTemplateRegistry();
        this.securityService = securityService != null ? securityService : new AiSecurityService(properties.getSecurity());
        // 将 yml 中配置的简单模板注册到注册表（默认版本、权重 1.0）
        this.templateRegistry.registerFromSimpleMap(properties.getTemplates());
        this.retryTemplate = buildRetryTemplate(properties);
        this.circuitBreakerDecorator = buildCircuitBreakerDecorator(properties);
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
        // 响应 PII 脱敏（按 security 配置开关）
        if (response.getContent() != null) {
            String maskedContent = securityService.maskPii(response.getContent());
            if (!maskedContent.equals(response.getContent())) {
                securityService.audit(resolveSessionId(request.getSessionId()), "RESPONSE_PII_MASKED",
                        "响应 content 已脱敏后返回");
                response.setContent(maskedContent);
            }
        }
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
                StringBuilder fullReasoning = new StringBuilder();
                try (CloseableHttpResponse httpResponse = httpClient.execute(buildHttpPost(request))) {
                    int code = httpResponse.getCode();
                    if (code >= 400) {
                        // 错误响应读取完整响应体用于异常信息，不进入流式解析
                        // 限制最大读取量防止超长错误体导致内存溢出
                        String errorBody = httpResponse.getEntity() != null
                                ? EntityUtils.toString(httpResponse.getEntity(), StandardCharsets.UTF_8, (int) properties.getMaxErrorBodySize()) : "";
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
                            line = line.substring("data:".length()).trim();
                        }
                        if (line.isEmpty() || "[DONE]".equals(line)) {
                            continue;
                        }
                        adapter.parseStreamLine(line, delta -> {
                            // 流式响应 PII 脱敏（按 security 配置开关）
                            String maskedDelta = securityService.maskPii(delta);
                            fullContent.append(maskedDelta);
                            sink.next(maskedDelta);
                        }, fullReasoning::append);
                    }
                }

                // 持久化完整对话到历史（已脱敏，含 reasoning_content）
                String sessionId = resolveSessionId(request.getSessionId());
                ChatResponse streamResponse = new ChatResponse();
                streamResponse.setContent(fullContent.toString());
                streamResponse.setReasoningContent(fullReasoning.toString());
                if (properties.isLogResponse()) {
                    log.info("[AI-STREAM] endpoint={}, elapsed={}ms, contentLength={}",
                            endpoint, System.currentTimeMillis() - start, fullContent.length());
                }
                // 将流式响应包装为 ChatResponse 后统一持久化（含 reasoningContent）
                persistHistoryForStream(sessionId, request, streamResponse);
                sink.complete();
            } catch (Exception e) {
                sink.error(e instanceof AiException ? e : new AiConnectException("流式对话失败: " + e.getMessage(), e));
            }
        });
    }

    @Override
    public Flux<StreamEvent> streamChatEvents(ChatRequest request) {
        return Flux.create(sink -> {
            try {
                request.setStream(true);
                prepareRequest(request);
                long start = System.currentTimeMillis();

                String endpoint = adapter.buildEndpoint(properties);
                String lastEventId = request.getLastEventId();
                // 断点续传：若设置了 lastEventId，记录是否已恢复（跳过历史事件直到匹配）
                // 使用数组容器以支持 lambda 内部修改
                final boolean[] resumed = {(lastEventId == null || lastEventId.isEmpty())};
                int eventSeq = 0;

                StringBuilder fullContent = new StringBuilder();
                StringBuilder fullReasoning = new StringBuilder();
                String sessionId = resolveSessionId(request.getSessionId());
                // 流式工具调用增量聚合器（DeepSeek / Qwen 思考+工具调用场景，tool_calls 分块返回）
                StreamToolCallAccumulator toolCallAcc = new StreamToolCallAccumulator();
                try (CloseableHttpResponse httpResponse = httpClient.execute(buildHttpPost(request))) {
                    int code = httpResponse.getCode();
                    if (code >= 400) {
                        // 错误响应限制读取量，防止超长错误体导致内存溢出
                        String errorBody = httpResponse.getEntity() != null
                                ? EntityUtils.toString(httpResponse.getEntity(), StandardCharsets.UTF_8, (int) properties.getMaxErrorBodySize()) : "";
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
                        if (line.startsWith("data:")) {
                            line = line.substring("data:".length()).trim();
                        }
                        if (line.isEmpty() || "[DONE]".equals(line)) {
                            continue;
                        }
                        // 工具调用增量聚合（仅在携带 tool_calls 的行触发）
                        adapter.parseStreamToolCalls(line, toolCallAcc);
                        final int seq = eventSeq;
                        adapter.parseStreamLine(line, delta -> {
                            // 流式响应 PII 脱敏（按 security 配置开关）
                            String maskedDelta = securityService.maskPii(delta);
                            fullContent.append(maskedDelta);
                            String eid = buildEventId(request.getSessionId(), seq);
                            // 断点续传：未恢复前跳过事件，直到匹配 lastEventId
                            if (!resumed[0]) {
                                if (eid.equals(lastEventId)) {
                                    resumed[0] = true;
                                }
                                return;
                            }
                            sink.next(StreamEvent.delta(maskedDelta, eid));
                        }, fullReasoning::append);
                        eventSeq++;
                    }
                }

                // 持久化完整对话到历史（含 reasoning_content 与流式 tool_calls）
                ChatResponse streamResponse = new ChatResponse();
                streamResponse.setContent(fullContent.toString());
                streamResponse.setReasoningContent(fullReasoning.toString());
                if (toolCallAcc.isStarted()) {
                    streamResponse.setToolCalls(toolCallAcc.resolve());
                }
                if (properties.isLogResponse()) {
                    log.info("[AI-STREAM] endpoint={}, elapsed={}ms, contentLength={}",
                            endpoint, System.currentTimeMillis() - start, fullContent.length());
                }
                persistHistoryForStream(sessionId, request, streamResponse);
                // 发送 done 事件，携带完成元数据
                java.util.Map<String, Object> doneMeta = new java.util.HashMap<>();
                doneMeta.put("model", properties.getModelName());
                doneMeta.put("contentLength", fullContent.length());
                doneMeta.put("elapsedMillis", System.currentTimeMillis() - start);
                if (toolCallAcc.isStarted()) {
                    doneMeta.put("tool_calls", toolCallAcc.resolve());
                }
                sink.next(StreamEvent.done(buildEventId(sessionId, eventSeq), doneMeta));
                sink.complete();
            } catch (Exception e) {
                // 客户端异常（HTTP 失败/解析异常等）走 sink.error，与 streamChat 行为一致，
                // 下游可通过 onError 感知失败；SSE error 事件（服务端推送）保持 next 语义
                sink.error(e instanceof AiException ? e : new AiConnectException("流式对话失败: " + e.getMessage(), e));
            }
        });
    }

    /**
     * 构建流式事件 ID（sessionId + 序号），用于断点续传的 Last-Event-ID
     */
    private String buildEventId(String sessionId, int seq) {
        String sid = sessionId != null && !sessionId.isEmpty() ? sessionId : properties.getDefaultSessionId();
        return sid + "-" + seq;
    }

    // ==================== 模板对话 API ====================

    @Override
    public String chatWithTemplate(String templateName, Map<String, Object> params) {
        return chat(buildTemplatedRequest(null, templateName, null, params)).getContent();
    }

    @Override
    public String chatWithTemplate(String sessionId, String templateName, Map<String, Object> params) {
        return chat(buildTemplatedRequest(sessionId, templateName, null, params)).getContent();
    }

    @Override
    public Flux<String> streamChatWithTemplate(String templateName, Map<String, Object> params) {
        return streamChat(buildTemplatedRequest(null, templateName, null, params));
    }

    @Override
    public String chatWithTemplateAB(String templateName, Map<String, Object> params) {
        PromptTemplate selected = templateRegistry.getTemplateForAB(templateName);
        if (log.isInfoEnabled()) {
            log.info("[AI] 模板 AB 路由: name={}, selectedVersion={}, weight={}",
                    selected.getName(), selected.getVersion(), selected.getWeight());
        }
        return chat(buildTemplatedRequest(null, templateName, selected.getVersion(), params)).getContent();
    }

    @Override
    public String chatWithTemplateVersion(String templateName, String version, Map<String, Object> params) {
        return chat(buildTemplatedRequest(null, templateName, version, params)).getContent();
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
        String resolved = resolveSessionId(sessionId);
        historyRepository.clear(resolved);
        // 同步移除会话登记，防止长期运行（如每请求随机会话ID）时集合无界增长
        knownSessions.remove(resolved);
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
        // 请求前置校验: prompt 必填，空请求直接快速失败，避免无意义的网络调用
        if (request == null || request.getPrompt() == null || request.getPrompt().trim().isEmpty()) {
            throw new AiException("AI_INVALID_REQUEST", "prompt 不能为空");
        }
        // 安全检查：越狱/提示注入拦截 + 请求 PII 脱敏（按 security 配置开关）
        String sanitizedPrompt = securityService.sanitize(request.getPrompt());
        if (sanitizedPrompt != null && !sanitizedPrompt.equals(request.getPrompt())) {
            securityService.audit(resolveSessionId(request.getSessionId()), "REQUEST_PII_MASKED",
                    "请求 prompt 已脱敏后发送至模型");
        }
        request.setPrompt(sanitizedPrompt);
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
        // Token 预算裁剪：超过 max-context-tokens 时从最旧历史开始丢弃（保留 system 消息与当前用户输入）
        trimHistoryByTokenBudget(request);
        if (properties.isLogRequest()) {
            AiLogUtils.logRequest(adapter.buildEndpoint(properties), adapter.getProviderName(), request, properties.getApiKey());
        }
    }

    /**
     * Token 预算裁剪：当历史消息总 token 数超过 history.max-context-tokens 时，
     * 从最旧的非 system 消息开始逐条丢弃，直至总 token 数低于阈值。
     * <p>
     * 裁剪策略：
     * <ul>
     *     <li>system 消息始终保留（角色设定不丢弃）；</li>
     *     <li>当前用户输入（request.prompt）不计入历史，但需为其预留 token 空间；</li>
     *     <li>从最旧历史开始丢弃 user/assistant 消息，直到总 token 数 <= 预算；</li>
     *     <li>若仅剩 system 消息仍超预算，则不再裁剪（system 消息不可丢弃）。</li>
     * </ul>
     * max-context-tokens <= 0 时不裁剪。
     * </p>
     *
     * @param request 聊天请求（历史列表会被原地修改）
     */
    private void trimHistoryByTokenBudget(ChatRequest request) {
        int maxContextTokens = properties.getHistory() != null ? properties.getHistory().getMaxContextTokens() : 0;
        if (maxContextTokens <= 0) {
            return;
        }
        List<AiMessage> history = request.getHistory();
        if (history == null || history.isEmpty()) {
            return;
        }
        // 预算需扣除当前用户输入的 token 占用
        int promptTokens = AiTokenCounter.estimate(request.getPrompt());
        int budget = Math.max(0, maxContextTokens - promptTokens);
        int totalTokens = AiTokenCounter.estimate(history);
        if (totalTokens <= budget) {
            return;
        }
        // 从最旧的非 system 消息开始逐条丢弃
        while (totalTokens > budget && !history.isEmpty()) {
            int removeIndex = -1;
            for (int i = 0; i < history.size(); i++) {
                if (!MessageRole.SYSTEM.getValue().equals(history.get(i).getRole())) {
                    removeIndex = i;
                    break;
                }
            }
            if (removeIndex < 0) {
                // 仅剩 system 消息，不再裁剪
                break;
            }
            AiMessage removed = history.remove(removeIndex);
            totalTokens -= AiTokenCounter.estimate(removed);
        }
        if (log.isDebugEnabled()) {
            log.debug("[AI] 上下文裁剪完成: maxContextTokens={}, promptTokens={}, 历史保留 {} 条, 估算 {} tokens",
                    maxContextTokens, promptTokens, history.size(), AiTokenCounter.estimate(history));
        }
    }

    /**
     * 带重试与熔断的执行入口：
     * 熔断在最外层（打开时直接快速失败，不进入重试，防止雪崩时请求堆积）；
     * 重试在内层，仅对 AiConnectException（网络类异常）重试，业务错误不重试。
     * 熔断失败计数同样只统计网络类异常（重试整体失败计 1 次）。
     */
    private ChatResponse executeWithRetry(ChatRequest request) {
        Supplier<ChatResponse> call = () -> {
            if (retryTemplate == null) {
                return doChat(request);
            }
            return retryTemplate.execute(context -> doChat(request));
        };
        return circuitBreakerDecorator.apply(call);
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
     *     <li>connectionRequestTimeout：从连接池获取连接的排队超时（pool-acquire-timeout，
     *         默认 10 秒）——必须在请求级显式设置，否则并发超过 max-connect 池耗尽时
     *         按 HttpClient5 默认排队 3 分钟才失败，生产上表现为请求假死
     *         （请求级存在 config 时客户端默认值的回退不可靠）。</li>
     * </ul>
     * </p>
     */
    private org.apache.hc.client5.http.config.RequestConfig buildRequestConfig() {
        org.apache.hc.client5.http.config.RequestConfig.Builder config =
                org.apache.hc.client5.http.config.RequestConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(properties.getTimeout()))
                        .setResponseTimeout(Timeout.ofMilliseconds(properties.getTimeout()))
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(properties.getPoolAcquireTimeout()));
        if (properties.getProxy() != null
                && properties.getProxy().getHost() != null && properties.getProxy().getPort() != null) {
            config.setProxy(new org.apache.hc.core5.http.HttpHost(
                    properties.getProxy().getHost(), properties.getProxy().getPort()));
        }
        return config.build();
    }

    /**
     * 根据模板名构建聊天请求：从模板注册表获取指定版本模板，占位符替换 + 会话绑定
     *
     * @param sessionId    会话ID（可为 null）
     * @param templateName 模板名称
     * @param version      模板版本号（null 表示使用默认版本）
     * @param params       占位符参数
     * @return 聊天请求
     */
    private ChatRequest buildTemplatedRequest(String sessionId, String templateName, String version, Map<String, Object> params) {
        PromptTemplate template;
        if (version != null && !version.isEmpty()) {
            template = templateRegistry.getTemplate(templateName, version);
        } else {
            template = templateRegistry.getTemplate(templateName);
        }
        ChatRequest request = new ChatRequest(template.render(params));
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
     * 持久化流式对话结果（含 reasoning_content）
     * <p>
     * 流式场景下 fullContent 和 fullReasoning 需分别累积，
     * 最终通过 ChatResponse 统一持久化，与同步路径保持一致。
     * </p>
     *
     * @param sessionId       会话ID
     * @param request         原始请求（用于获取 prompt）
     * @param streamResponse  流式响应包装对象（content/reasoningContent 已填充）
     */
    private void persistHistoryForStream(String sessionId, ChatRequest request, ChatResponse streamResponse) {
        try {
            historyRepository.append(sessionId, AiMessage.user(request.getPrompt()));
            if (streamResponse.getReasoningContent() != null
                    && !streamResponse.getReasoningContent().isEmpty()) {
                historyRepository.append(sessionId,
                        AiMessage.assistant(streamResponse.getContent(), streamResponse.getReasoningContent()));
            } else {
                historyRepository.append(sessionId, AiMessage.assistant(streamResponse.getContent()));
            }
        } catch (Exception e) {
            log.warn("流式会话历史持久化失败: {}", e.getMessage());
        }
    }

    /**
     * 持久化本轮对话（用户消息 + 助手回复）
     * <p>思考模式场景下同时保存 reasoningContent，供后续请求回传（DeepSeek 工具调用场景必填）。</p>
     */
    private void persistHistory(ChatRequest request, ChatResponse response) {
        try {
            String sessionId = resolveSessionId(request.getSessionId());
            historyRepository.append(sessionId, AiMessage.user(request.getPrompt()));
            // 有 reasoning_content 时使用含推理内容的消息，否则使用普通消息
            if (response.getReasoningContent() != null && !response.getReasoningContent().isEmpty()) {
                historyRepository.append(sessionId,
                        AiMessage.assistant(response.getContent(), response.getReasoningContent()));
            } else {
                historyRepository.append(sessionId, AiMessage.assistant(response.getContent()));
            }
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
        return properties.getDefaultSessionId();
    }

    /**
     * 构建熔断装饰函数：
     * 未启用返回恒等函数；启用但 classpath 缺失 resilience4j 时启动快速失败；
     * 启用且依赖存在时委托 {@link AiResilience4jCircuitBreaker} 创建（依赖隔离在该类内）。
     */
    private Function<Supplier<ChatResponse>, ChatResponse> buildCircuitBreakerDecorator(AiCustomProperties props) {
        if (props.getCircuitBreaker() == null || !props.getCircuitBreaker().isEnable()) {
            return Supplier::get;
        }
        if (!ClassUtils.isPresent(CIRCUIT_BREAKER_CLASS, DefaultAiClient.class.getClassLoader())) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: circuit-breaker.enable=true "
                    + "但 classpath 缺失 resilience4j 依赖，请引入 io.github.resilience4j:"
                    + "resilience4j-spring-boot2（Spring Boot 2.x）或 resilience4j-spring-boot3（Spring Boot 3.x）");
        }
        return AiResilience4jCircuitBreaker.create(props);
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
        // 推理模型（o1/o3 系列等）生成较慢，若 timeout 偏低则发出启动警告
        if (properties.getTimeout() < properties.getReasoningModelMinTimeout() && isReasoningModel(properties.getModelName())) {
            log.warn("[AI] 当前模型 {} 为推理模型，但 spring.ai.custom.timeout={}ms 低于配置的最低建议值 {}ms，"
                    + "可能导致生成未完成即超时。建议将 timeout 调整至合理范围。",
                    properties.getModelName(), properties.getTimeout(), properties.getReasoningModelMinTimeout());
        }
        validateRange("max-connect", properties.getMaxConnect(), 1);
        validateRange("max-tokens", properties.getMaxTokens(), 1);
        // history.max-context-tokens >= 0（0 表示不限制）
        if (properties.getHistory() != null && properties.getHistory().getMaxContextTokens() < 0) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: "
                    + "history.max-context-tokens 必须 >= 0，当前: " + properties.getHistory().getMaxContextTokens());
        }
        if (properties.getTemperature() < 0 || properties.getTemperature() > 2) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: temperature 取值范围 0~2，当前: "
                    + properties.getTemperature());
        }
        if (properties.getRetry() != null && properties.getRetry().isEnable()
                && properties.getRetry().getMaxAttempts() < 1) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: retry.max-attempts 必须 >= 1");
        }
        if (properties.getCircuitBreaker() != null && properties.getCircuitBreaker().isEnable()) {
            CircuitBreakerProperties cb = properties.getCircuitBreaker();
            if (cb.getFailureRateThreshold() < 1 || cb.getFailureRateThreshold() > 100) {
                throw new IllegalStateException("[spring.ai.custom] 配置校验失败: "
                        + "circuit-breaker.failure-rate-threshold 取值范围 1~100，当前: " + cb.getFailureRateThreshold());
            }
            validateRange("circuit-breaker.sliding-window-size", cb.getSlidingWindowSize(), 1);
            validateRange("circuit-breaker.minimum-number-of-calls", cb.getMinimumNumberOfCalls(), 1);
            validateRange("circuit-breaker.permitted-number-of-calls-in-half-open-state",
                    cb.getPermittedNumberOfCallsInHalfOpenState(), 1);
            validateRange("circuit-breaker.wait-duration-in-open-state", cb.getWaitDurationInOpenState(), 1);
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
    private void validateRange(String name, long value, long min) {
        if (value < min) {
            throw new IllegalStateException("[spring.ai.custom] 配置校验失败: " + name + " 必须 >= " + min + "，当前: " + value);
        }
    }

    /**
     * 检测模型名称是否为推理模型（o1/o3 系列等），用于启动时超时预警。
     * <p>先进行前缀匹配（{@code startsWith}，更精确），再进行关键词子串匹配；
     * 业务方可通过 {@code spring.ai.custom.reasoning-model-prefixes} 和
     * {@code spring.ai.custom.reasoning-model-keywords} 配置列表动态扩展。</p>
     */
    private boolean isReasoningModel(String modelName) {
        if (modelName == null || modelName.isEmpty()) {
            return false;
        }
        String lower = modelName.toLowerCase();
        List<String> prefixes = properties.getReasoningModelPrefixes();
        if (prefixes != null) {
            for (String prefix : prefixes) {
                if (lower.startsWith(prefix)) {
                    return true;
                }
            }
        }
        List<String> keywords = properties.getReasoningModelKeywords();
        if (keywords != null) {
            for (String keyword : keywords) {
                if (lower.contains(keyword)) {
                    return true;
                }
            }
        }
        return false;
    }
}
