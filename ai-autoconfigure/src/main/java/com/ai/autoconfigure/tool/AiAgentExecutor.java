package com.ai.autoconfigure.tool;

import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

    /** 默认最大迭代次数（构造时注入，业务方可通过构造 ChatRequest 覆盖） */
    private final int defaultMaxIterations;

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry) {
        this(aiClient, toolRegistry, new ObjectMapper(), null, DEFAULT_MAX_ITERATIONS);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry, ObjectMapper objectMapper) {
        this(aiClient, toolRegistry, objectMapper, null, DEFAULT_MAX_ITERATIONS);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry,
                           ObjectMapper objectMapper, AiHistoryRepository historyRepository) {
        this(aiClient, toolRegistry, objectMapper, historyRepository, DEFAULT_MAX_ITERATIONS);
    }

    public AiAgentExecutor(AiClient aiClient, AiToolRegistry toolRegistry,
                           ObjectMapper objectMapper, AiHistoryRepository historyRepository,
                           int defaultMaxIterations) {
        this.aiClient = aiClient;
        this.toolRegistry = toolRegistry;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.historyRepository = historyRepository;
        this.defaultMaxIterations = defaultMaxIterations > 0 ? defaultMaxIterations : DEFAULT_MAX_ITERATIONS;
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

            // 调用模型
            lastResponse = aiClient.chat(loopRequest);

            // 本轮 assistant 消息
            AiMessage assistantMsg = AiMessage.assistant(lastResponse.getContent());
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

            // 执行所有 tool_calls
            List<AiMessage.ToolCall> toolCalls = lastResponse.getToolCalls();
            log.info("[AI-AGENT] 迭代 #{} 触发工具调用: {} 个", iteration, toolCalls.size());
            for (AiMessage.ToolCall tc : toolCalls) {
                String toolResult = executeToolCall(tc);
                AiMessage toolMsg = AiMessage.tool(tc.getId(), toolResult);
                messages.add(toolMsg);
                // 持久化 tool 结果消息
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
     */
    private String executeToolCall(AiMessage.ToolCall tc) {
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

        // 执行工具
        try {
            String result = tool.execute(args);
            log.info("[AI-AGENT] 工具执行成功: name={}, args={}, result 长度={}",
                    tc.getName(), tc.getArguments(), result != null ? result.length() : 0);
            return result != null ? result : "";
        } catch (AiException ae) {
            // AI 相关异常（如连接超时）
            log.warn("[AI-AGENT] 工具执行失败(AI): name={}, error={}", tc.getName(), ae.getMessage());
            return "[工具错误] " + ae.getMessage();
        } catch (Exception e) {
            // 业务异常（如网络请求失败、数据不存在）
            log.warn("[AI-AGENT] 工具执行失败: name={}, args={}, error={}",
                    tc.getName(), tc.getArguments(), e.getMessage());
            return "[工具错误] " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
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
}
