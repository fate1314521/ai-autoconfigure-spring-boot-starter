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

    /** 单次工具执行最大耗时毫秒数，> 0 时生效（超时后该次工具执行结果回传错误消息） */
    private int toolTimeout = 30000;

    /**
     * Agent 对话上下文最大 Token 数估算上限（启发式）。
     * <p>每轮循环开始前，对当前消息列表做 token 预算裁剪，
     * 防止多轮迭代后上下文无限增长导致 API 报错。
     * 默认 0 表示不裁剪（兼容原有行为）。</p>
     */
    private int maxContextTokens = 0;

    /**
     * Agent 工具执行线程池最大线程数，默认 10。
     * <p>当单次迭代中模型触发多个 tool_calls 时，并发执行工具调用；
     * 使用有界线程池避免无上限创建线程导致资源耗尽。
     * 设置为 0 或负数时使用默认值 10。</p>
     */
    private int toolPoolMaxThreads = 10;

    /**
     * Agent 实例名称，用于工具执行线程命名（{@code ai-agent-tool-exec-{instanceName}}）。
     * <p>多实例/多 Agent 场景下可避免线程同名，便于日志与线程栈定位来源；留空回退 default。</p>
     */
    private String instanceName = "aiAgentExecutor";

    /**
     * 批量工具结果收集 join 超时毫秒数（对所有工具完成前等待的最大时长）。
     * <p>当 {@code toolTimeout &lt;= 0}（即单个工具无超时限制）时，此值作为兜底保护：
     * 若线程池已饱和且工具任务未取消，{@code CompletableFuture::join} 可能无限等待；
     * 设置此值后，所有工具结果收集将受此上限约束，超时后抛异常终止本轮迭代。</p>
     * <p>默认 60000ms（60秒），业务方可根据工具实际耗时调整。</p>
     */
    private int toolJoinTimeout = 60000;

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

    public int getMaxContextTokens() {
        return maxContextTokens;
    }

    public void setMaxContextTokens(int maxContextTokens) {
        this.maxContextTokens = maxContextTokens;
    }

    public int getToolPoolMaxThreads() {
        return toolPoolMaxThreads;
    }

    public void setToolPoolMaxThreads(int toolPoolMaxThreads) {
        this.toolPoolMaxThreads = toolPoolMaxThreads;
    }

    public String getInstanceName() {
        return instanceName;
    }

    public void setInstanceName(String instanceName) {
        this.instanceName = instanceName;
    }

    public int getToolJoinTimeout() {
        return toolJoinTimeout;
    }

    public void setToolJoinTimeout(int toolJoinTimeout) {
        this.toolJoinTimeout = toolJoinTimeout;
    }
}
