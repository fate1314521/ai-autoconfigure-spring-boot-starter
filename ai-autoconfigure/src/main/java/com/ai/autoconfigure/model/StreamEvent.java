package com.ai.autoconfigure.model;

import java.util.HashMap;
import java.util.Map;

/**
 * 流式响应事件模型
 * <p>
 * 封装 SSE 流式响应的结构化事件，支持：
 * <ul>
 *     <li>eventType：事件类型（delta / done / error）</li>
 *     <li>data：事件数据（增量文本 / 完成信息 / 错误信息）</li>
 *     <li>eventId：事件唯一 ID，用于断点续传（Last-Event-ID）</li>
 *     <li>metadata：扩展元数据（token 用量、模型名等）</li>
 * </ul>
 * 前端可根据 eventType 分发处理：delta 追加文本、done 关闭连接、error 展示错误。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class StreamEvent {

    /** 事件类型：增量文本 */
    public static final String TYPE_DELTA = "delta";

    /** 事件类型：流结束 */
    public static final String TYPE_DONE = "done";

    /** 事件类型：错误 */
    public static final String TYPE_ERROR = "error";

    /** 事件类型 */
    private final String eventType;

    /** 事件数据 */
    private final String data;

    /** 事件 ID（用于断点续传） */
    private final String eventId;

    /** 扩展元数据 */
    private final Map<String, Object> metadata;

    public StreamEvent(String eventType, String data, String eventId, Map<String, Object> metadata) {
        this.eventType = eventType;
        this.data = data;
        this.eventId = eventId;
        this.metadata = metadata != null ? metadata : new HashMap<>();
    }

    /**
     * 创建增量文本事件
     *
     * @param delta   增量文本
     * @param eventId 事件 ID
     * @return StreamEvent
     */
    public static StreamEvent delta(String delta, String eventId) {
        return new StreamEvent(TYPE_DELTA, delta, eventId, null);
    }

    /**
     * 创建完成事件
     *
     * @param eventId  事件 ID
     * @param metadata 完成元数据（如 totalTokens、model）
     * @return StreamEvent
     */
    public static StreamEvent done(String eventId, Map<String, Object> metadata) {
        return new StreamEvent(TYPE_DONE, "[DONE]", eventId, metadata);
    }

    /**
     * 创建错误事件
     *
     * @param errorMessage 错误信息
     * @param eventId      事件 ID
     * @return StreamEvent
     */
    public static StreamEvent error(String errorMessage, String eventId) {
        return new StreamEvent(TYPE_ERROR, errorMessage, eventId, null);
    }

    /**
     * 序列化为 SSE 协议文本
     * <p>
     * 格式：
     * <pre>
     * id: {eventId}
     * event: {eventType}
     * data: {data}
     *
     * </pre>
     * </p>
     *
     * @return SSE 协议文本
     */
    public String toSse() {
        StringBuilder sb = new StringBuilder();
        if (eventId != null && !eventId.isEmpty()) {
            sb.append("id: ").append(eventId).append('\n');
        }
        sb.append("event: ").append(eventType).append('\n');
        sb.append("data: ").append(data != null ? data : "").append('\n');
        sb.append('\n');
        return sb.toString();
    }

    public String getEventType() {
        return eventType;
    }

    public String getData() {
        return data;
    }

    public String getEventId() {
        return eventId;
    }

    public Map<String, Object> getMetadata() {
        return metadata;
    }

    @Override
    public String toString() {
        return "StreamEvent{eventType='" + eventType + "', eventId='" + eventId
                + "', data='" + (data != null && data.length() > 50 ? data.substring(0, 50) + "..." : data) + "'}";
    }
}
