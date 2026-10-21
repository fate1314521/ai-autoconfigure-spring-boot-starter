package com.ai.autoconfigure.tool;

import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.ai.autoconfigure.security.AiSecurityService;
import com.ai.autoconfigure.util.AiTokenCounter;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/**
 * AI Agent 循环执行器（function calling 场景）
 * <p>
 * 编排流程：chat with tools → parse tool_calls → execute each tool via registry
 * → append tool results as role='tool' messages → re-chat until no more tool_calls
 * or max-iterations reached。
 * <p>退路处理：
 * <ul>
 *     <li>工具不存在：回传错误消息，请求模型调整策略</li>
 *     <li>工具执行异常：捕获异常，将堆栈/错误信息回传给模型</li>
 *     <li>JSON 解析失败：回传原始 arguments 文本，请求模型修正格式</li>
 *     <li>超过最大迭代次数：终止循环，返回最后一次模型响应（含 tool_calls 列表）</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiAgentExecutor {

    private static final Logger log = LoggerFactory.getLogger(AiAgentExecutor.class);

    /** 默认最大迭代次数，防止模型陷入工具调用循环 */
    public static final int DEFAULT_MAX_ITERATIONS = 10;

    private final AiClient aiClient;
    private final AiToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;
    private final AiHistoryRepository historyRepository;
    private final AiSecurityService securityService;

    /** 默认最大迭代次数（构造时注入，业务方可通过构造 ChatRequest 覆盖） */
    private final int defaultMaxIterations;

    /** 单次工具执行超时毫秒数，<= 0 表示不限制 */
    private final int toolTimeout;

    /** Agent 上下文最大 Token 数估算上限（启发式）。
     * > 0 时每轮循环开始前对消息列表做裁剪，默认 0 表示不裁剪。 */
    private final int maxContextTokens;

    /** Agent 工具执行线程池最大线程数，默认 10。
     * 使用有界 ThreadPoolExecutor 避免无上限创建线程导致资源耗尽。 */
    private final int toolPoolMaxThreads;

    /** Agent 实例名称，用于线程命名，便于多实例场景下区分日志来源。 */
    private final String instanceName;

    /** 默认工具执行线程池最大线程数 */
    private static final int DEFAULT_TOOL_POOL_MAX_THREADS = 10;

    /** 默认实例名称 */
    private static final String DEFAULT_INSTANCE_NAME = "default";

    /**
     * 批量工具结果收集超时毫秒数。
     * <p>当 {@code toolTimeout &lt;= 0}（单工具无超时）时，此值作为兜底：
     * 若线程池饱和且任务未取消，{@code CompletableFuture::join} 可能无限等待；
     * 设置此值后，所有工具结果收集受此上限约束，超时后抛异常终止本轮迭代。</p>
     * &lt;=0 表示不限制（原有行为）。 */
    private final int toolJoinTimeout;

    /**
     * 工具执行线程池（daemon 线程，避免阻止 JVM 退出）。
     * 使用有界 ThreadPoolExecutor：core=max，allowCoreThreadTimeout=true，
     * 队列采用 LinkedBlockingQueue（容量 = maxThreads），实现公平调度。
     */
    private volatile ExecutorService toolExecutor;

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry) {
        this(aiClient, toolRegistry, new ObjectMapper(), null, DEFAULT_MAX_ITERATIONS, 0, null, 0, DEFAULT_TOOL_POOL_MAX_THREADS, DEFAULT_INSTANCE_NAME, 0);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this(aiClient, toolRegistry, objectMapper, null, DEFAULT_MAX_ITERATIONS, 0, null, 0, DEFAULT_TOOL_POOL_MAX_THREADS, DEFAULT_INSTANCE_NAME, 0);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry,
                           ObjectMapper objectMapper, AiHistoryRepository historyRepository) {
        this(aiClient, toolRegistry, objectMapper, historyRepository, DEFAULT_MAX_ITERATIONS, 0, null, 0, DEFAULT_TOOL_POOL_MAX_THREADS, DEFAULT_INSTANCE_NAME, 0);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry,
                           ObjectMapper objectMapper, AiHistoryRepository historyRepository,
                           int defaultMaxIterations) {
        this(aiClient, toolRegistry, objectMapper, historyRepository, defaultMaxIterations, 0, null, 0, DEFAULT_TOOL_POOL_MAX_THREADS, DEFAULT_INSTANCE_NAME, 0);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry,
                           ObjectMapper objectMapper, AiHistoryRepository historyRepository,
                           int defaultMaxIterations, int toolTimeout) {
        this(aiClient, toolRegistry, objectMapper, historyRepository,
                defaultMaxIterations, toolTimeout, null, 0, DEFAULT_TOOL_POOL_MAX_THREADS, DEFAULT_INSTANCE_NAME, 0);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry,
                           ObjectMapper objectMapper, AiHistoryRepository historyRepository,
                           int defaultMaxIterations, int toolTimeout,
                           AiSecurityService securityService, int maxContextTokens,
                           int toolPoolMaxThreads, String instanceName, int toolJoinTimeout) {
        this.aiClient = aiClient;
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.historyRepository = historyRepository;
        this.securityService = securityService;
        this.defaultMaxIterations = defaultMaxIterations > 0 ? defaultMaxIterations : DEFAULT_MAX_ITERATIONS;
        this.toolTimeout = toolTimeout > 0 ? toolTimeout : 0;
        this.maxContextTokens = maxContextTokens;
        this.toolPoolMaxThreads = toolPoolMaxThreads > 0 ? toolPoolMaxThreads : DEFAULT_TOOL_POOL_MAX_THREADS;
        this.instanceName = (instanceName != null && !instanceName.isEmpty()) ? instanceName : DEFAULT_INSTANCE_NAME;
        this.toolJoinTimeout = toolJoinTimeout > 0 ? toolJoinTimeout : 0;
    }

    /**
     * 懒获取工具执行线程池（daemon 线程，支持多工具并行执行）。
     * 使用有界 ThreadPoolExecutor：corePoolSize = maxThreads，
     * maximumPoolSize = maxThreads，队列容量 = maxThreads（LinkedBlockingQueue），
     * allowCoreThreadTimeOut = true，避免无上限创建线程导致资源耗尽。
     */
    private ExecutorService getToolExecutor() {
        if (toolExecutor == null) {
            synchronized (this) {
                if (toolExecutor == null) {
                    final int poolMax = toolPoolMaxThreads;
                    final String threadNamePrefix = "ai-agent-tool-exec-" + instanceName;
                    java.util.concurrent.ThreadFactory factory = r -> {
                        Thread t = new Thread(r, threadNamePrefix);
                        t.setDaemon(true);
                        return t;
                    };
                    toolExecutor = new ThreadPoolExecutor(
                            poolMax, poolMax,
                            60L, TimeUnit.SECONDS,
                            new LinkedBlockingQueue<>(poolMax),
                            factory);
                }
            }
        }
        return toolExecutor;
    }

    /**
     * 执行 Agent 对话（使用注册表全部工具，迭代次数取配置默认值）
     *
     * @param prompt 用户输入
     * @return 最终模型文本
     */
    public String chat(String prompt) {
        return chat(new ChatRequest(prompt), defaultMaxIterations);
    }

    /**
     * 执行 Agent 对话（使用配置默认迭代次数）
     *
     * @param request 聊天请求（history / systemPrompt 等生效）
     * @return 最终模型文本
     */
    public String chat(ChatRequest request) {
        return chat(request, defaultMaxIterations);
    }

    /**
     * 执行 Agent 对话（指定最大迭代次数）
     *
     * @param request       聊天请求（history / systemPrompt 等生效）
     * @param maxIterations 最大迭代次数（防止死循环，建议 5-15）
     * @return 最终模型文本
     */
    public String chat(ChatRequest request, int maxIterations) {
        if (toolRegistry.isEmpty()) {
            throw new IllegalStateException("[AI-AGENT] AiToolRegistry 为空，请先注册工具");
        }

        // 注入注册表全部工具定义到请求
        request.setTools(toolRegistry.toToolDefinitions());

        // 安全检查：越狱检测 + PII 脱敏（与安全服务联动，不影响主流程）
        String originalPrompt = request.getPrompt();
        String sanitizedPrompt = securityService != null ? securityService.sanitize(originalPrompt) : originalPrompt;
        if (sanitizedPrompt != null && !sanitizedPrompt.equals(originalPrompt)) {
            securityService.audit(request.getSessionId(), "AGENT_REQUEST_PII_MASKED",
                    "agent 入口 prompt 已脱敏后处理");
        }
        request.setPrompt(sanitizedPrompt);

        // 工作消息列表（clone 历史 + user 输入）— history 可能为 null，用防御性副本
        List<AiMessage> history = request.getHistory();
        List<AiMessage> messages = new ArrayList<>(
                history != null ? history : Collections.<AiMessage>emptyList());
        messages.add(AiMessage.user(request.getPrompt()));

        int iteration = 0;
        ChatResponse lastResponse = null;
        while (iteration < maxIterations) {
            iteration++;
            log.debug("[AI-AGENT] 迭代 #{} 开始, 当前消息数={}", iteration, messages.size());

            // Token 预算裁剪：防止多轮迭代后上下文无限增长
            if (maxContextTokens > 0) {
                trimMessages(messages, maxContextTokens);
            }

            // 构建本轮 ChatRequest
            ChatRequest loopRequest = new ChatRequest();
            loopRequest.setPrompt(""); // prompt 已在 messages 中
            loopRequest.setHistory(messages);
            loopRequest.setSystemPrompt(request.getSystemPrompt());
            loopRequest.setSessionId(request.getSessionId());
            loopRequest.setModelName(request.getModelName());
            loopRequest.setMaxTokens(request.getMaxTokens());
            loopRequest.setTemperature(request.getTemperature());
            loopRequest.setTools(request.getTools());
            loopRequest.setParallelToolCalls(request.getParallelToolCalls());
            loopRequest.setToolChoice(request.getToolChoice());

            // 调用模型
            lastResponse = aiClient.chat(loopRequest);

            // 本轮 assistant 消息
            // 保留 reasoningContent（DeepSeek 工具调用场景下必须回传上一轮推理内容）
            AiMessage assistantMsg = lastResponse.getReasoningContent() != null && !lastResponse.getReasoningContent().isEmpty()
                    ? AiMessage.assistant(lastResponse.getContent(), lastResponse.getReasoningContent())
                    : AiMessage.assistant(lastResponse.getContent());
            if (lastResponse.hasToolCalls()) {
                assistantMsg.setToolCalls(lastResponse.getToolCalls());
            }
            messages.add(assistantMsg);

            // 持久化 assistant 消息（有 sessionId + historyRepository 时）
            persistIfNeeded(request.getSessionId(), assistantMsg);

            // 判断：模型无 tool_calls → 结束
            if (!lastResponse.hasToolCalls()) {
                log.debug("[AI-AGENT] 迭代 #{} 完成, 模型返回最终文本, content 长度={}",
                        iteration, lastResponse.getContent() != null ? lastResponse.getContent().length() : 0);
                return lastResponse.getContent();
            }

            // 并发执行所有 tool_calls，结果按原始顺序排列
            List<AiMessage.ToolCall> toolCalls = lastResponse.getToolCalls();
            log.info("[AI-AGENT] 迭代 #{} 触发工具调用: {} 个", iteration, toolCalls.size());

            List<CompletableFuture<AiMessage>> futures = toolCalls.stream()
                    .map(tc -> CompletableFuture.supplyAsync(
                            () -> {
                                String result = executeToolCall(tc, toolTimeout);
                                return AiMessage.tool(tc.getId(), result);
                            },
                            getToolExecutor()
                    ))
                    .collect(Collectors.toList());

            List<AiMessage> toolMessages = collectToolResults(futures, toolJoinTimeout);

            for (AiMessage toolMsg : toolMessages) {
                messages.add(toolMsg);
                persistIfNeeded(request.getSessionId(), toolMsg);
            }
        }

        // 超过最大迭代次数：返回最后一次模型响应（兜底）
        log.warn("[AI-AGENT] 达到最大迭代次数 {}，终止循环, 返回最后一次 content", maxIterations);
        if (lastResponse != null && lastResponse.hasToolCalls()) {
            // 最后一次仍是 tool_calls：返回 content + 提示
            String partial = lastResponse.getContent() != null ? lastResponse.getContent() : "";
            return partial + "\n\n[系统提示] 已达到最大工具调用次数 " + maxIterations + "，请根据现有信息回答。";
        }
        return lastResponse != null ? lastResponse.getContent() : "";
    }

    /**
     * 执行单个 tool_call，返回结果文本（含退路处理）
     *
     * @param tc          工具调用信息
     * @param toolTimeout 单次工具执行超时毫秒数（<= 0 表示不限制）
     */
    private String executeToolCall(AiMessage.ToolCall tc, int toolTimeout) {
        AiTool tool = toolRegistry.getTool(tc.getName());
        if (tool == null) {
            log.warn("[AI-AGENT] 工具不存在: name={}", tc.getName());
            return "[工具错误] 名为 '" + tc.getName() + "' 的工具未注册";
        }

        // 解析参数 JSON
        Map<String, Object> args;
        try {
            if (tc.getArguments() == null || tc.getArguments().isEmpty()) {
                args = new HashMap<>();
            } else {
                args = objectMapper.readValue(tc.getArguments(),
                        new TypeReference<Map<String, Object>>() {});
            }
        } catch (Exception e) {
            log.warn("[AI-AGENT] 工具参数 JSON 解析失败: name={}, args={}, error={}",
                    tc.getName(), tc.getArguments(), e.getMessage());
            return "[工具错误] 参数 JSON 解析失败: " + e.getMessage()
                    + "，原始参数: " + tc.getArguments();
        }

        // 执行工具（支持超时控制）
        if (toolTimeout > 0) {
            return sanitizeToolResult(executeToolWithTimeout(tool, args, tc, toolTimeout));
        }
        return sanitizeToolResult(executeToolWithoutTimeout(tool, args, tc));
    }

    /** 带超时的工具执行：通过 Future.get(timeout) 实现，Java 8 兼容 */
    private String executeToolWithTimeout(AiTool tool, Map<String, Object> args,
                                           AiMessage.ToolCall tc, int timeoutMs) {
        Future<String> future = getToolExecutor().submit(() -> tool.execute(args));
        try {
            String result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            log.info("[AI-AGENT] 工具执行成功: name={}, args={}, result 长度={}",
                    tc.getName(), tc.getArguments(), result != null ? result.length() : 0);
            return result != null ? result : "";
        } catch (TimeoutException te) {
            future.cancel(true);
            log.warn("[AI-AGENT] 工具执行超时: name={}, timeoutMs={}, args={}",
                    tc.getName(), timeoutMs, tc.getArguments());
            return "[工具错误] 执行超时(" + timeoutMs + "ms): " + tc.getName();
        } catch (Exception e) {
            log.warn("[AI-AGENT] 工具执行异常: name={}, error={}", tc.getName(), e.getMessage());
            return handleToolExecutionError(tc, e);
        }
    }

    /** 无超时约束的工具执行（同步调用） */
    private String executeToolWithoutTimeout(AiTool tool, Map<String, Object> args,
                                              AiMessage.ToolCall tc) {
        try {
            String result = tool.execute(args);
            log.info("[AI-AGENT] 工具执行成功: name={}, args={}, result 长度={}",
                    tc.getName(), tc.getArguments(), result != null ? result.length() : 0);
            return result != null ? result : "";
        } catch (AiException ae) {
            log.warn("[AI-AGENT] 工具执行失败(AI): name={}, error={}", tc.getName(), ae.getMessage());
            return "[工具错误] " + ae.getMessage();
        } catch (Exception e) {
            log.warn("[AI-AGENT] 工具执行失败: name={}, args={}, error={}",
                    tc.getName(), tc.getArguments(), e.getMessage());
            return handleToolExecutionError(tc, e);
        }
    }

    /** 统一处理工具执行异常，返回错误提示文本 */
    private String handleToolExecutionError(AiMessage.ToolCall tc, Exception e) {
        if (e instanceof AiException) {
            return "[工具错误] " + e.getMessage();
        }
        // 包装非 AI 异常（业务/网络/数据异常等）
        String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return "[工具错误] " + msg;
    }

    /**
     * 工具执行结果 PII 脱敏：防止工具返回内容（如数据库查询结果、第三方 API 响应）
     * 携带敏感信息直接进入对话上下文，绕过请求侧 sanitize() 检查。
     */
    private String sanitizeToolResult(String result) {
        if (result == null || securityService == null) {
            return result;
        }
        return securityService.maskPii(result);
    }

    /**
     * 收集所有工具执行结果，对每个 Future 施加 join 超时保护。
     * <p>
     * 当 {@code toolJoinTimeout &lt;= 0} 时使用 {@link CompletableFuture#join()}（原有行为）。
     * 当 {@code toolJoinTimeout &gt; 0} 时使用 {@link CompletableFuture#get(long, java.util.concurrent.TimeUnit)}，
     * 超时时取消对应 future 并记录警告，不会阻塞主线程。
     * </p>
     *
     * @param futures         工具执行结果 future 列表
     * @param joinTimeoutMs   join 超时毫秒数（&lt;=0 表示不限制）
     * @return 按原始工具调用顺序排列的结果消息列表
     */
    private List<AiMessage> collectToolResults(List<CompletableFuture<AiMessage>> futures, int joinTimeoutMs) {
        List<AiMessage> results = new ArrayList<>(futures.size());
        for (int i = 0; i < futures.size(); i++) {
            CompletableFuture<AiMessage> future = futures.get(i);
            try {
                if (joinTimeoutMs > 0) {
                    results.add(future.get(joinTimeoutMs, TimeUnit.MILLISECONDS));
                } else {
                    results.add(future.join());
                }
            } catch (TimeoutException te) {
                future.cancel(true);
                log.warn("[AI-AGENT] 工具结果收集超时: futureIndex={}, joinTimeoutMs={}", i, joinTimeoutMs);
                // 用空消息占位，保持与 toolCalls 顺序一致，避免后续消息索引错乱
                results.add(null);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                future.cancel(true);
                log.warn("[AI-AGENT] 工具结果收集被中断: futureIndex={}", i);
                results.add(null);
            } catch (ExecutionException ee) {
                log.warn("[AI-AGENT] 工具结果收集异常: futureIndex={}, error={}", i, ee.getCause() != null ? ee.getCause().getMessage() : ee.getMessage());
                results.add(null);
            }
        }
        return results;
    }

    /**
     * 将消息持久化到历史仓库（有 sessionId + historyRepository 时生效）。
     * 独立 try-catch 包裹持久化逻辑，历史持久化失败不影响 agent 主流程。
     */
    private void persistIfNeeded(String sessionId, AiMessage message) {
        if (sessionId == null || sessionId.isEmpty() || historyRepository == null) {
            return;
        }
        try {
            historyRepository.append(sessionId, message);
        } catch (Exception e) {
            log.warn("[AI-AGENT] 历史持久化失败(忽略): role={}, error={}",
                    message.getRole(), e.getMessage());
        }
    }

    /**
     * Token 预算裁剪：当消息列表总 token 数超过 maxContextTokens 时，
     * 从最旧的非 system 消息开始逐条丢弃，直至低于预算。
     * <p>system 消息始终保留，当前 user 输入不计入历史（在 messages 中作为最后一条）。</p>
     *
     * @param messages       工作消息列表（原地修改）
     * @param maxContextTokens 最大 token 预算（>0 时生效）
     */
    private void trimMessages(List<AiMessage> messages, int maxContextTokens) {
        int totalTokens = AiTokenCounter.estimate(messages);
        if (totalTokens <= maxContextTokens) {
            return;
        }
        // 从最旧的非 system 消息开始逐条丢弃（保留末尾的 system 和当前用户输入）
        while (totalTokens > maxContextTokens && messages.size() > 1) {
            int removeIndex = -1;
            for (int i = 0; i < messages.size(); i++) {
                if (!"system".equals(messages.get(i).getRole())) {
                    removeIndex = i;
                    break;
                }
            }
            if (removeIndex < 0) {
                break; // 仅剩 system 消息，不可丢弃
            }
            AiMessage removed = messages.remove(removeIndex);
            totalTokens -= AiTokenCounter.estimate(removed);
        }
        log.debug("[AI-AGENT] token 裁剪完成: messages={}, tokens≈{}", messages.size(),
                AiTokenCounter.estimate(messages));
    }
}
