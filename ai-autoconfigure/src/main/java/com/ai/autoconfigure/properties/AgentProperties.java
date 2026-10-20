package com.ai.autoconfigure.properties;

/**
 * AI Agent（Function Calling）相关配置
 * <p>
 * 绑定路径: spring.ai.custom.agent.*
 *
 * @author ai-autoconfigure
 */
public class AgentProperties {

    /** Agent 循环最大迭代次数（防止模型陷入工具调用死循环），默认 10；0 或负数回退为 10 */
    private int maxIterations = 10;

    /** 单次工具执行最大耗时毫秒数，默认 30000（超时后该次工具执行结果回传错误消息） */
    private int toolTimeout = 30000;

    public int getMaxIterations() {
        return maxIterations;
    }

    public void setMaxIterations(int maxIterations) {
        this.maxIterations = maxIterations;
    }

    public int getToolTimeout() {
        return toolTimeout;
    }

    public void setToolTimeout(int toolTimeout) {
        this.toolTimeout = toolTimeout;
    }
}
