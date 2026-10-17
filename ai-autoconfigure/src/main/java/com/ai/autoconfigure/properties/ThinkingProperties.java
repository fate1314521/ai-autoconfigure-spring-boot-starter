package com.ai.autoconfigure.properties;

/**
 * 思考模式（推理）配置属性
 * <p>
 * 不同厂商对思考模式的支持方式不同（均结合各厂商官方文档映射）：
 * <ul>
 *     <li>openai：映射为 {@code reasoning_effort}（仅 o 系列 / gpt-5 等推理模型支持，
 *         官方取值 none / minimal / low / medium / high / xhigh）</li>
 *     <li>deepseek：映射为 {@code "thinking": {"type": "enabled"/"disabled"}}（默认 enabled）
 *         或 {@code reasoning_effort}（官方取值 high / max，服务端兼容映射 low/medium→high、
 *         xhigh→max；level=none 映射为关闭思考模式）</li>
 *     <li>qwen：映射为 {@code enable_thinking}（qwen3 等混合思考模型，true 需配合流式输出）</li>
 *     <li>ollama：映射为 {@code think}（支持 true / false / 模型定义的字符串等级）</li>
 * </ul>
 * 默认不启用（enable 为 null 时不向下发送任何思考参数，保证普通模型零影响）。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class ThinkingProperties {

    /** 是否启用思考模式；null 表示未配置（不发送思考参数） */
    private Boolean enable;

    /** 思考强度等级：openai 取 none/minimal/low/medium/high/xhigh；deepseek 取 high/max（low/medium/xhigh 服务端兼容映射，none 映射为关闭思考）；ollama 取模型定义字符串（如 low/medium/high） */
    private String level;

    public Boolean getEnable() {
        return enable;
    }

    public void setEnable(Boolean enable) {
        this.enable = enable;
    }

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }
}
