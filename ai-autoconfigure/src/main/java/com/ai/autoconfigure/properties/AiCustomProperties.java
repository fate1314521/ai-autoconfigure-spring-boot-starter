package com.ai.autoconfigure.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 自定义配置属性类
 * <p>
 * 绑定前缀: spring.ai.custom
 * 业务方只需在 application.yml 中配置该前缀下的属性即可启用 AI 能力。
 * </p>
 *
 * @author ai-autoconfigure
 */
@ConfigurationProperties(prefix = "spring.ai.custom")
public class AiCustomProperties {

    /** 总开关，默认 false，设为 true 时自动装配 AI 相关 Bean */
    private boolean enable = false;

    /** 模型厂商: openai / deepseek / qwen / ollama */
    private String provider = "openai";

    /** API 密钥（Ollama 本地部署可为空） */
    private String apiKey;

    /** 模型服务基础地址 */
    private String baseUrl;

    /** 模型名称 */
    private String modelName = "gpt-3.5-turbo";

    /** HTTP 超时毫秒数，默认 60000。
     * 对 OpenAI o1/o3 等推理模型（生成较慢）建议 60000ms+；
     * 普通对话模型（gpt-3.5/gpt-4）可使用 30000ms。</p>
     */
    private int timeout = 60000;

    /** 连接池最大连接数，默认 10 */
    private int maxConnect = 10;

    /** 从连接池获取连接的排队超时毫秒数，默认 10000；并发超过 max-connect 时排队等待上限 */
    private int poolAcquireTimeout = 10000;

    /** 空闲连接驱逐间隔秒数，默认 30；短于防火墙/代理空闲超时可避免复用失效连接 */
    private int idleEvictSeconds = 30;

    /** 健康探测超时毫秒数，默认 5000；须远小于业务超时，防止 /actuator/health 被 AI 服务挂起拖垮 */
    private int healthTimeout = 5000;

    /** 代理配置（可选） */
    private ProxyProperties proxy = new ProxyProperties();

    /** 流式响应配置 */
    private StreamProperties stream = new StreamProperties();

    /** Token 数量上限，默认 1024 */
    private int maxTokens = 1024;

    /** 温度参数，控制随机性，默认 0.7 */
    private double temperature = 0.7;

    /** 重试配置 */
    private RetryProperties retry = new RetryProperties();

    /** 熔断配置（Resilience4j，可选功能，默认关闭） */
    private CircuitBreakerProperties circuitBreaker = new CircuitBreakerProperties();

    /** 是否打印请求日志 */
    private boolean logRequest = true;

    /** 是否打印响应日志 */
    private boolean logResponse = false;

    /** 鉴权请求头名称，默认 Authorization（部分网关使用 api-key / x-api-key 等可自定义） */
    private String authHeader = "Authorization";

    /** 鉴权值前缀，默认 "Bearer "（可配置为空串以直接发送裸 api-key） */
    private String authValuePrefix = "Bearer ";

    /** 默认会话ID，未显式指定 sessionId 时的会话标识 */
    private String defaultSessionId = "default";

    /** 全局自定义参数，合并进所有请求体（顶层字段，可透传任意厂商支持参数） */
    private Map<String, Object> customParams;

    /** 预设消息模板：模板名 -> 模板文本，占位符格式 {paramName} */
    private Map<String, String> templates = new LinkedHashMap<>();

    /** 思考模式（推理）配置 */
    private ThinkingProperties thinking = new ThinkingProperties();

    /** 会话历史存储配置 */
    private HistoryProperties history = new HistoryProperties();

    /** 向量嵌入配置 */
    private EmbeddingProperties embedding = new EmbeddingProperties();

    /** 安全审计配置（PII 脱敏、越狱拦截） */
    private AiSecurityProperties security = new AiSecurityProperties();

    /** Agent（Function Calling）配置 */
    private AgentProperties agent = new AgentProperties();

    /** 向量存储配置（redis / pgvector / milvus 等外部存储统一抽象） */
    private VectorStoreProperties vectorStore = new VectorStoreProperties();

    /** RAG 检索增强配置（切分 / 向量化 / 检索 / 重排统一封装） */
    private RagProperties rag = new RagProperties();

    /** 多实例配置：实例名 -> 实例属性，未配置的字段继承全局 */
    private Map<String, AiInstanceProperties> instances = new LinkedHashMap<>();

    /**
     * 推理模型名称前缀列表，用于启动超时预警检测。
     * <p>默认包含 OpenAI 推理系列（o1/o3/o4/gpt-5）；业务方使用其他推理模型时请追加前缀，
     * 例如 {@code spring.ai.custom.reasoning-model-prefixes: ["deepseek-r", "claude-opus"]}</p>
     */
    private List<String> reasoningModelPrefixes = new ArrayList<>(Arrays.asList(
            "o1", "o3", "o4", "gpt-5"));

    /**
     * 推理模型名称关键词列表（子串匹配），与 {@link #reasoningModelPrefixes} 配合使用。
     * <p>默认包含 deepseek-r 系列；业务方可追加自定义关键词。</p>
     */
    private List<String> reasoningModelKeywords = new ArrayList<>(Arrays.asList(
            "r1", "deepseek-r"));

    /**
     * 推理模型最低建议超时毫秒数，低于此值时启动阶段输出 WARN。
     * <p>默认 45000ms；推理模型生成较慢，建议业务方将其 timeout 配置于此值以上。</p>
     */
    private int reasoningModelMinTimeout = 45000;

    /**
     * 错误响应体最大读取字节数，防止模型返回超长错误信息导致内存溢出。
     * <p>默认 8192 字节（8KB）；业务方可根据实际错误响应大小调整。</p>
     */
    private long maxErrorBodySize = 8192L;

    // ==================== Getter / Setter ====================

    public boolean isEnable() {
        return enable;
    }

    public void setEnable(boolean enable) {
        this.enable = enable;
    }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public int getTimeout() {
        return timeout;
    }

    public void setTimeout(int timeout) {
        this.timeout = timeout;
    }

    public int getMaxConnect() {
        return maxConnect;
    }

    public void setMaxConnect(int maxConnect) {
        this.maxConnect = maxConnect;
    }

    public int getPoolAcquireTimeout() {
        return poolAcquireTimeout;
    }

    public void setPoolAcquireTimeout(int poolAcquireTimeout) {
        this.poolAcquireTimeout = poolAcquireTimeout;
    }

    public int getIdleEvictSeconds() {
        return idleEvictSeconds;
    }

    public void setIdleEvictSeconds(int idleEvictSeconds) {
        this.idleEvictSeconds = idleEvictSeconds;
    }

    public int getHealthTimeout() {
        return healthTimeout;
    }

    public void setHealthTimeout(int healthTimeout) {
        this.healthTimeout = healthTimeout;
    }

    public ProxyProperties getProxy() {
        return proxy;
    }

    public void setProxy(ProxyProperties proxy) {
        this.proxy = proxy;
    }

    public StreamProperties getStream() {
        return stream;
    }

    public void setStream(StreamProperties stream) {
        this.stream = stream;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }

    public double getTemperature() {
        return temperature;
    }

    public void setTemperature(double temperature) {
        this.temperature = temperature;
    }

    public RetryProperties getRetry() {
        return retry;
    }

    public void setRetry(RetryProperties retry) {
        this.retry = retry;
    }

    public CircuitBreakerProperties getCircuitBreaker() {
        return circuitBreaker;
    }

    public void setCircuitBreaker(CircuitBreakerProperties circuitBreaker) {
        this.circuitBreaker = circuitBreaker;
    }

    public boolean isLogRequest() {
        return logRequest;
    }

    public void setLogRequest(boolean logRequest) {
        this.logRequest = logRequest;
    }

    public boolean isLogResponse() {
        return logResponse;
    }

    public void setLogResponse(boolean logResponse) {
        this.logResponse = logResponse;
    }

    public String getAuthHeader() {
        return authHeader;
    }

    public void setAuthHeader(String authHeader) {
        this.authHeader = authHeader;
    }

    public String getAuthValuePrefix() {
        return authValuePrefix;
    }

    public void setAuthValuePrefix(String authValuePrefix) {
        this.authValuePrefix = authValuePrefix;
    }

    public String getDefaultSessionId() {
        return defaultSessionId;
    }

    public void setDefaultSessionId(String defaultSessionId) {
        this.defaultSessionId = defaultSessionId;
    }

    public Map<String, Object> getCustomParams() {
        return customParams;
    }

    public void setCustomParams(Map<String, Object> customParams) {
        this.customParams = customParams;
    }

    public Map<String, String> getTemplates() {
        return templates;
    }

    public void setTemplates(Map<String, String> templates) {
        this.templates = templates;
    }

    public ThinkingProperties getThinking() {
        return thinking;
    }

    public void setThinking(ThinkingProperties thinking) {
        this.thinking = thinking;
    }

    public HistoryProperties getHistory() {
        return history;
    }

    public void setHistory(HistoryProperties history) {
        this.history = history;
    }

    public EmbeddingProperties getEmbedding() {
        return embedding;
    }

    public void setEmbedding(EmbeddingProperties embedding) {
        this.embedding = embedding;
    }

    public AiSecurityProperties getSecurity() {
        return security;
    }

    public void setSecurity(AiSecurityProperties security) {
        this.security = security;
    }

    public AgentProperties getAgent() {
        return agent;
    }

    public void setAgent(AgentProperties agent) {
        this.agent = agent;
    }

    public Map<String, AiInstanceProperties> getInstances() {
        return instances;
    }

    public void setInstances(Map<String, AiInstanceProperties> instances) {
        this.instances = instances;
    }

    public VectorStoreProperties getVectorStore() {
        return vectorStore;
    }

    public void setVectorStore(VectorStoreProperties vectorStore) {
        this.vectorStore = vectorStore;
    }

    public RagProperties getRag() {
        return rag;
    }

    public void setRag(RagProperties rag) {
        this.rag = rag;
    }

    public List<String> getReasoningModelPrefixes() {
        return reasoningModelPrefixes;
    }

    public void setReasoningModelPrefixes(List<String> reasoningModelPrefixes) {
        this.reasoningModelPrefixes = reasoningModelPrefixes;
    }

    public List<String> getReasoningModelKeywords() {
        return reasoningModelKeywords;
    }

    public void setReasoningModelKeywords(List<String> reasoningModelKeywords) {
        this.reasoningModelKeywords = reasoningModelKeywords;
    }

    public int getReasoningModelMinTimeout() {
        return reasoningModelMinTimeout;
    }

    public void setReasoningModelMinTimeout(int reasoningModelMinTimeout) {
        this.reasoningModelMinTimeout = reasoningModelMinTimeout;
    }

    public long getMaxErrorBodySize() {
        return maxErrorBodySize;
    }

    public void setMaxErrorBodySize(long maxErrorBodySize) {
        this.maxErrorBodySize = maxErrorBodySize;
    }
}
