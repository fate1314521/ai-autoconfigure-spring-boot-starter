package com.ai.autoconfigure.model;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流式工具调用（tool_calls）增量聚合器
 * <p>
 * SSE 流式响应中，模型返回的工具调用是分块增量的：
 * <ul>
 *     <li>第一个 chunk：tool_calls[i].function.name 首次出现；</li>
 *     <li>后续 chunk：tool_calls[i].function.arguments 以 JSON 片段增量返回（需按分片拼接）；</li>
 *     <li>并行工具调用时多个 tool_call 通过 {@code index} 区分（OpenAI/DeepSeek/Qwen 均遵循）。</li>
 * </ul>
 * 本聚合器按 {@code index} 归并各分片，最终 {@link #resolve()} 输出完整的工具调用列表，
 * 供流式工具调用链路（DeepSeek / Qwen 思考+工具调用场景）与同步链路行为对齐。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class StreamToolCallAccumulator {

    /** index → 聚合中的工具调用（保留插入顺序，保证并行调用按序输出） */
    private final Map<Integer, AiMessage.ToolCall> pending = new LinkedHashMap<>();

    /** 是否已开始接收工具调用分片（用于流结束时的空判断） */
    private boolean started;

    /**
     * 累计一行 SSE data（含 delta.tool_calls）中的工具调用增量。
     * <pre>
     * delta.tool_calls = [
     *   { "index":0, "id":"call_x", "type":"function",
     *     "function":{"name":"get_weather","arguments":"{\"city\""} }
     * ]
     * </pre>
     *
     * @param deltaWithToolCalls 已解析的 delta JsonNode（含 tool_calls 数组）；无 tool_calls 时忽略
     */
    public void accumulate(JsonNode deltaWithToolCalls) {
        if (deltaWithToolCalls == null) {
            return;
        }
        JsonNode toolCallsNode = deltaWithToolCalls.path("tool_calls");
        if (!toolCallsNode.isArray() || toolCallsNode.size() == 0) {
            return;
        }
        started = true;
        for (JsonNode chunk : toolCallsNode) {
            int index = chunk.path("index").asInt(0);
            AiMessage.ToolCall call = pending.get(index);
            if (call == null) {
                call = new AiMessage.ToolCall();
                pending.put(index, call);
            }
            // id 仅在首个分片中携带，后续分片为空，不覆盖
            String id = chunk.path("id").asText(null);
            if (id != null && !id.isEmpty()) {
                call.setId(id);
            }
            JsonNode fn = chunk.path("function");
            if (!fn.isMissingNode()) {
                // function.name 仅在首个分片携带
                String name = fn.path("name").asText(null);
                if (name != null && !name.isEmpty()) {
                    call.setName(name);
                }
                // function.arguments 增量拼接
                String argsDelta = fn.path("arguments").asText("");
                if (!argsDelta.isEmpty()) {
                    String existing = call.getArguments();
                    call.setArguments(existing != null ? existing + argsDelta : argsDelta);
                }
            }
        }
    }

    /**
     * 是否已开始接收到工具调用分片
     */
    public boolean isStarted() {
        return started;
    }

    /**
     * 检查当前 index 对应的工具调用是否已完整（有 id 且有非空 name）。
     * <p>
     * 用于 Ollama 流式协议去重：Ollama 每条 chunk 中 tool_calls 是完整对象（非增量分片），
     * 重复 chunk 会导致同一 tool_call 被累加多次，需通过此方法跳过已完成条目。
     * </p>
     *
     * @param index 工具调用索引
     * @return true 表示该 index 已完整，后续 chunk 中同 index 可跳过
     */
    public boolean isDuplicateOrComplete(int index) {
        AiMessage.ToolCall call = pending.get(index);
        if (call == null) {
            return false;
        }
        // id 非空且 name 非空视为已完成
        return call.getId() != null && !call.getId().isEmpty()
                && call.getName() != null && !call.getName().isEmpty();
    }

    /**
     * 直接添加一个已完成的工具调用（用于 Ollama 等协议，每条 chunk 包含完整 tool_call 对象）。
     * <p>
     * 仅当该 index 尚未存在时才会添加，避免重复。
     * </p>
     *
     * @param index 工具调用索引
     * @param call  完整的工具调用对象
     */
    public void addCompleteCall(int index, AiMessage.ToolCall call) {
        if (call == null || pending.containsKey(index)) {
            return;
        }
        pending.put(index, call);
        started = true;
    }

    /**
     * 输出聚合完成的完整工具调用列表（按 index 顺序）。
     * 未开始接收时返回空列表。
     */
    public List<AiMessage.ToolCall> resolve() {
        return new ArrayList<>(pending.values());
    }

    /**
     * 重置聚合状态（新一轮流式调用前调用）
     */
    public void reset() {
        pending.clear();
        started = false;
    }
}
