package com.ai.autoconfigure.tool;

import com.ai.autoconfigure.model.ChatRequest.ToolDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 工具注册表（function calling 场景）
 * <p>
 * 业务方实现 {@link AiTool} 接口并注册为 Spring Bean 后，
 * 自动配置会将其注册到此注册表，模型在 function calling 时可从中发现可用工具。</p>
 * <p>
 * 线程安全（ConcurrentHashMap），支持运行时动态注册/移除（用于测试或热插拔场景）。</p>
 *
 * @author ai-autoconfigure
 */
public class AiToolRegistry {

    private static final Logger log = LoggerFactory.getLogger(AiToolRegistry.class);

    /** 工具名 → 工具实例 */
    private final Map<String, AiTool> tools = new ConcurrentHashMap<>();

    /**
     * 注册一个工具（同名覆盖）
     */
    public void register(AiTool tool) {
        if (tool == null || tool.getName() == null) {
            log.warn("[AI-TOOL] 跳过注册: tool 或 tool.getName() 为空");
            return;
        }
        tools.put(tool.getName(), tool);
        log.info("[AI-TOOL] 已注册工具: name={}, desc={}", tool.getName(),
                tool.getDescription() != null && tool.getDescription().length() > 50
                        ? tool.getDescription().substring(0, 50) + "..." : tool.getDescription());
    }

    /**
     * 批量注册
     */
    public void registerAll(Collection<AiTool> toolList) {
        if (toolList == null) {
            return;
        }
        for (AiTool tool : toolList) {
            register(tool);
        }
    }

    /**
     * 按名称获取工具
     *
     * @param name 工具名
     * @return 工具实例，未找到返回 null
     */
    public AiTool getTool(String name) {
        return tools.get(name);
    }

    /**
     * 判断是否包含指定工具
     */
    public boolean hasTool(String name) {
        return tools.containsKey(name);
    }

    /**
     * 获取全部已注册工具（按注册顺序）
     */
    public List<AiTool> getAll() {
        return new ArrayList<>(tools.values());
    }

    /**
     * 转换为模型 API 可识别的 ToolDefinition 列表（按注册顺序）
     * <p>直接传给 ChatRequest.setTools()</p>
     */
    public List<ToolDefinition> toToolDefinitions() {
        List<ToolDefinition> defs = new ArrayList<>();
        for (AiTool tool : getAll()) {
            defs.add(tool.toToolDefinition());
        }
        return defs;
    }

    /**
     * 工具数量
     */
    public int size() {
        return tools.size();
    }

    /**
     * 是否为空
     */
    public boolean isEmpty() {
        return tools.isEmpty();
    }

    /**
     * 移除工具（运行时热插拔场景）
     */
    public void remove(String name) {
        AiTool removed = tools.remove(name);
        if (removed != null) {
            log.info("[AI-TOOL] 已移除工具: name={}", name);
        }
    }

    /**
     * 清空全部工具
     */
    public void clear() {
        tools.clear();
    }
}
