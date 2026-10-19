package com.ai.autoconfigure.client;

import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.model.StreamEvent;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

/**
 * AI 客户端核心接口（对外门面，统一入口）
 * <p>
 * 业务项目直接注入此接口使用 AI 能力，无需关心底层 HTTP 通讯细节。
 * 支持同步对话、多轮对话、SSE 流式对话、模板对话、文本向量化、会话历史管理。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface AiClient {

    /**
     * 普通同步对话
     *
     * @param prompt 用户输入
     * @return 模型返回的完整文本
     */
    String chat(String prompt);

    /**
     * 支持多轮对话，携带历史消息、角色、参数
     *
     * @param request 聊天请求（包含 prompt、history、systemPrompt、sessionId 等）
     * @return 聊天响应
     */
    ChatResponse chat(ChatRequest request);

    /**
     * SSE 流式对话，返回 Flux 流式结果
     * <p>
     * 仅当项目引入 reactor-core 时可用。
     * 每个 Flux 元素为模型返回的增量文本片段。
     * </p>
     *
     * @param request 聊天请求（stream 需为 true）
     * @return 增量文本流
     */
    Flux<String> streamChat(ChatRequest request);

    /**
     * SSE 流式对话（结构化事件），返回 Flux<StreamEvent>
     * <p>
     * 每个事件包含 eventType（delta/done/error）、data、eventId，
     * 支持断点续传：请求中设置 lastEventId 后，服务端从该事件之后继续推送。
     * 前端可通过 event.getType() 分发处理：delta 追加文本、done 关闭连接、error 展示错误。
     * </p>
     *
     * @param request 聊天请求（stream 需为 true，可设置 lastEventId 断点续传）
     * @return 结构化事件流
     */
    Flux<StreamEvent> streamChatEvents(ChatRequest request);

    /**
     * 按预设模板对话（模板在 yml 的 spring.ai.custom.templates 中配置）
     * <p>使用默认会话</p>
     *
     * @param templateName 模板名称
     * @param params       模板占位符参数
     * @return 模型返回的完整文本
     */
    String chatWithTemplate(String templateName, Map<String, Object> params);

    /**
     * 按预设模板对话，支持指定会话（多会话隔离）
     *
     * @param sessionId    会话ID
     * @param templateName 模板名称
     * @param params       模板占位符参数
     * @return 模型返回的完整文本
     */
    String chatWithTemplate(String sessionId, String templateName, Map<String, Object> params);

    /**
     * 按预设模板进行 SSE 流式对话
     *
     * @param templateName 模板名称
     * @param params       模板占位符参数
     * @return 增量文本流
     */
    Flux<String> streamChatWithTemplate(String templateName, Map<String, Object> params);

    /**
     * 按预设模板的 AB 实验版本进行对话（按权重随机选择模板版本）
     * <p>支持多版本模板灰度发布，每次调用按权重随机选择一个版本渲染</p>
     *
     * @param templateName 模板名称
     * @param params       模板占位符参数
     * @return 模型返回的完整文本
     */
    String chatWithTemplateAB(String templateName, Map<String, Object> params);

    /**
     * 按预设模板的指定版本进行对话
     *
     * @param templateName 模板名称
     * @param version      模板版本号
     * @param params       模板占位符参数
     * @return 模型返回的完整文本
     */
    String chatWithTemplateVersion(String templateName, String version, Map<String, Object> params);

    /**
     * 文本向量化（单条）
     * <p>需配置 spring.ai.custom.embedding.model-name 启用</p>
     *
     * @param text 待向量化的文本
     * @return 文本向量
     */
    float[] embed(String text);

    /**
     * 文本向量化（批量），返回向量顺序与输入文本顺序一致
     *
     * @param texts 待向量化的文本列表
     * @return 向量列表
     */
    List<float[]> embed(List<String> texts);

    /**
     * 获取指定会话的历史消息
     *
     * @param sessionId 会话ID
     * @return 历史消息列表
     */
    List<AiMessage> getHistory(String sessionId);

    /**
     * 清空指定会话的历史记录
     *
     * @param sessionId 会话ID
     */
    void clearHistory(String sessionId);

    /**
     * 清空所有会话历史
     */
    void clearAllHistory();
}
