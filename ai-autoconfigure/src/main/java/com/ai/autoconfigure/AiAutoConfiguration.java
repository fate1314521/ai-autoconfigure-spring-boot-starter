package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.adapter.AiProviderAdapterRegistry;
import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.client.AiClientFactory;
import com.ai.autoconfigure.client.AiClientRegistry;
import com.ai.autoconfigure.client.DefaultAiClient;
import com.ai.autoconfigure.client.DefaultAiClientRegistry;
import com.ai.autoconfigure.health.AiHealthIndicator;
import com.ai.autoconfigure.interceptor.AiRequestInterceptor;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.ai.autoconfigure.repository.InMemoryAiHistoryRepository;
import com.ai.autoconfigure.repository.RedisAiHistoryRepository;
import com.ai.autoconfigure.security.AiSecurityService;
import com.ai.autoconfigure.template.AiPromptTemplateRegistry;
import com.ai.autoconfigure.template.PromptTemplate;
import com.ai.autoconfigure.tool.AiAgentExecutor;
import com.ai.autoconfigure.tool.AiTool;
import com.ai.autoconfigure.tool.AiToolRegistry;
import com.ai.autoconfigure.vector.AiEmbeddingAdapter;
import com.ai.autoconfigure.vector.AiVectorStore;
import com.ai.autoconfigure.vector.InMemoryVectorStore;
import com.ai.autoconfigure.vector.MilvusVectorStore;
import com.ai.autoconfigure.vector.PgVectorStore;
import com.ai.autoconfigure.vector.RedisVectorStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * AI 自动配置主类
 * <p>
 * 当 {@code spring.ai.custom.enable=true} 时自动装配以下 Bean：
 * <ul>
 *     <li>{@link AiProviderAdapterRegistry}：厂商适配器注册表（内置四厂商 + 业务方自定义适配器 Bean）</li>
 *     <li>{@link CloseableHttpClient}：带连接池、超时、代理的 HTTP 客户端（全部实例共享）</li>
 *     <li>{@link AiHistoryRepository}：会话历史仓库（memory / redis，可自定义覆盖）</li>
 *     <li>{@link AiClient}：对外门面客户端（可自定义覆盖）</li>
 *     <li>{@link AiClientRegistry}：多实例注册表（instances 配置的实例 + default 主客户端）</li>
 *     <li>{@link AiVectorStore}：向量存储（默认内存实现，可自定义覆盖）</li>
 *     <li>{@link AiHealthIndicator}：健康检查（需引入 actuator）</li>
 * </ul>
 * 自定义厂商：业务方声明 {@link AiProviderAdapter} Bean（getProviderName 返回自定义厂商名），
 * 即自动注册进注册表，配置 {@code spring.ai.custom.provider=<厂商名>} 即可使用。
 * </p>
 *
 * @author ai-autoconfigure
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "spring.ai.custom", name = "enable", havingValue = "true")
@EnableConfigurationProperties(AiCustomProperties.class)
public class AiAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AiAutoConfiguration.class);

    /**
     * 厂商适配器注册表：预置内置厂商（openai / deepseek / qwen / ollama），
     * 并自动注册业务方声明的全部 {@link AiProviderAdapter} Bean（同名厂商覆盖内置实现）。
     * <p>主客户端、多实例、健康检查均从注册表按 provider 配置解析适配器，
     * 因此自定义厂商无需修改任何自动配置代码。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiProviderAdapterRegistry.class)
    public AiProviderAdapterRegistry aiProviderAdapterRegistry(ObjectProvider<AiProviderAdapter> customAdapters) {
        AiProviderAdapterRegistry registry = new AiProviderAdapterRegistry();
        // 1. 注册内置厂商
        AiClientFactory.createBuiltInAdapters().forEach(registry::register);
        // 2. 注册业务方自定义厂商适配器 Bean（同名覆盖内置）
        customAdapters.orderedStream().forEach(adapter -> {
            registry.register(adapter);
            log.info("[AI] 已注册自定义厂商适配器: {}", adapter.getProviderName());
        });
        return registry;
    }

    /**
     * 创建 HTTP 客户端：连接池（max-connect）、超时（timeout）、可选代理（支持用户名密码认证）。
     * 主客户端与全部多实例共享该客户端（超时/代理在请求级配置，互不影响）。
     * 同时开启空闲/过期连接驱逐，避免代理或防火墙断连后复用失效连接。
     * <p>超时体系（三层）：</p>
     * <ul>
     *     <li>connectTimeout：建立 TCP 连接超时（timeout）；</li>
     *     <li>responseTimeout：等待响应/相邻数据包的超时（timeout，流式下为两段数据最大间隔）；</li>
     *     <li>connectionRequestTimeout：从连接池获取连接的排队超时（pool-acquire-timeout，
     *         防止池耗尽时按 HttpClient5 默认排队 3 分钟导致请求假死）。</li>
     * </ul>
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(CloseableHttpClient.class)
    public CloseableHttpClient aiHttpClient(AiCustomProperties properties) {
        PoolingHttpClientConnectionManager connectionManager = new PoolingHttpClientConnectionManager();
        connectionManager.setMaxTotal(properties.getMaxConnect());
        connectionManager.setDefaultMaxPerRoute(properties.getMaxConnect());

        RequestConfig.Builder configBuilder = RequestConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(properties.getTimeout()))
                .setResponseTimeout(Timeout.ofMilliseconds(properties.getTimeout()))
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(properties.getPoolAcquireTimeout()));
        HttpClientBuilder clientBuilder = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .evictExpiredConnections()
                .evictIdleConnections(Timeout.ofSeconds(properties.getIdleEvictSeconds()));

        if (properties.getProxy() != null
                && properties.getProxy().getHost() != null && !properties.getProxy().getHost().isEmpty()
                && properties.getProxy().getPort() != null) {
            HttpHost proxy = new HttpHost(properties.getProxy().getHost(), properties.getProxy().getPort());
            configBuilder.setProxy(proxy);
            // 代理认证（可选）：配置 username 后自动附加凭据
            if (properties.getProxy().getUsername() != null && !properties.getProxy().getUsername().isEmpty()) {
                BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
                credentialsProvider.setCredentials(
                        new AuthScope(properties.getProxy().getHost(), properties.getProxy().getPort()),
                        new UsernamePasswordCredentials(properties.getProxy().getUsername(),
                                properties.getProxy().getPassword() != null
                                        ? properties.getProxy().getPassword().toCharArray() : null));
                clientBuilder.setDefaultCredentialsProvider(credentialsProvider);
                log.info("[AI] 已启用代理(带认证): {}:{}", properties.getProxy().getHost(), properties.getProxy().getPort());
            } else {
                log.info("[AI] 已启用代理: {}:{}", properties.getProxy().getHost(), properties.getProxy().getPort());
            }
        }
        // 代理设置完成后再构建默认请求配置（RequestConfig 不可变，先构建会导致代理不生效）
        clientBuilder.setDefaultRequestConfig(configBuilder.build());
        return clientBuilder.build();
    }

    /**
     * 会话历史仓库（memory 类型）：默认内存实现，支持 history.max-messages 裁剪最旧消息，
     * 仅当 history.type 未配置或为 memory 时创建（与 redis 类型互斥，避免多 Bean 冲突）
     */
    @Bean
    @ConditionalOnProperty(prefix = "spring.ai.custom.history", name = "type",
            havingValue = "memory", matchIfMissing = true)
    @ConditionalOnMissingBean(AiHistoryRepository.class)
    public AiHistoryRepository inMemoryAiHistoryRepository(AiCustomProperties properties) {
        return new InMemoryAiHistoryRepository(
                properties.getHistory() != null ? properties.getHistory().getMaxMessages() : 0);
    }

    /**
     * 向量存储：默认内存实现（余弦相似度检索）。
     * <p>当 {@code spring.ai.custom.vector-store.type} 未配置或为 memory 时创建，
     * 外部存储（redis/pgvector/milvus）由各自子条件配置类在 type 匹配时创建（互斥）。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiVectorStore.class)
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "memory", matchIfMissing = true)
    public AiVectorStore aiVectorStore() {
        return new InMemoryVectorStore();
    }

    // ==================== 外部向量存储条件配置（与 memory 互斥） ====================

    /**
     * Redis 向量存储：type=redis 且 classpath 存在 Spring Data Redis 时创建。
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "redis", matchIfMissing = false)
    static class AiVectorStoreRedisConfiguration {

        @Bean
        @ConditionalOnMissingBean(AiVectorStore.class)
        public AiVectorStore aiRedisVectorStore(AiCustomProperties properties,
                                                ObjectProvider<StringRedisTemplate> redisTemplate) {
            StringRedisTemplate template = redisTemplate.getIfAvailable();
            if (template == null) {
                throw new IllegalStateException(
                        "[spring.ai.custom] vector-store.type=redis 需要引入 spring-boot-starter-data-redis 并配置 Redis 连接");
            }
            return new RedisVectorStore(template, properties.getVectorStore());
        }
    }

    /**
     * Redis 向量存储缺失依赖守卫：type=redis 但 classpath 无 Spring Data Redis 时快速失败。
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "redis", matchIfMissing = false)
    static class AiVectorStoreRedisMissingDependencyGuard {
        @Bean
        public Object aiVectorStoreRedisMissingDependencyGuard() {
            throw new IllegalStateException(
                    "[spring.ai.custom] vector-store.type=redis 需要引入 spring-boot-starter-data-redis 依赖");
        }
    }

    /**
     * PGVector 向量存储：type=pgvector 且 classpath 存在 JDBC DataSource 时创建。
     * <p>同时兼容 Boot 2（javax.sql.DataSource）和 Boot 3（jakarta.sql.DataSource），
     * Bean 方法参数用 ObjectProvider<Object> + 运行时反射判断，避免编译期强绑定。</p>
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "pgvector", matchIfMissing = false)
    static class AiVectorStorePgConfiguration {

        @Bean
        @ConditionalOnMissingBean(AiVectorStore.class)
        @ConditionalOnClass(name = {"javax.sql.DataSource", "jakarta.sql.DataSource"})
        public AiVectorStore aiPgVectorStore(AiCustomProperties properties,
                                             ObjectProvider<Object> dataSource) {
            Object ds = dataSource.getIfAvailable();
            if (ds == null || !hasGetConnection(ds)) {
                throw new IllegalStateException(
                        "[spring.ai.custom] vector-store.type=pgvector 需要配置 DataSource Bean（引入 spring-boot-starter-jdbc + 数据库驱动 + pgvector 扩展）");
            }
            return new PgVectorStore(ds, properties.getVectorStore());
        }

        /** 通用判断：对象是否有 getConnection() 方法（Data 源标识） */
        private boolean hasGetConnection(Object obj) {
            try {
                obj.getClass().getMethod("getConnection");
                return true;
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
    }

    /**
     * PGVector 缺失依赖守卫（Boot 2/3 均无 DataSource 时快速失败）。
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass({"javax.sql.DataSource", "jakarta.sql.DataSource"})
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "pgvector", matchIfMissing = false)
    static class AiVectorStorePgMissingDependencyGuard {
        @Bean
        public Object aiVectorStorePgMissingDependencyGuard() {
            throw new IllegalStateException(
                    "[spring.ai.custom] vector-store.type=pgvector 需要引入 spring-boot-starter-jdbc 依赖并配置 DataSource");
        }
    }

    /**
     * Milvus 向量存储：type=milvus 且 classpath 存在 Milvus SDK 时创建。
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.milvus.v2.client.MilvusClientV2")
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "milvus", matchIfMissing = false)
    static class AiVectorStoreMilvusConfiguration {

        @Bean
        @ConditionalOnMissingBean(AiVectorStore.class)
        public AiVectorStore aiMilvusVectorStore(AiCustomProperties properties) {
            return new MilvusVectorStore(properties.getVectorStore());
        }
    }

    /**
     * Milvus 缺失依赖守卫。
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("io.milvus.v2.client.MilvusClientV2")
    @ConditionalOnProperty(prefix = "spring.ai.custom.vector-store", name = "type",
            havingValue = "milvus", matchIfMissing = false)
    static class AiVectorStoreMilvusMissingDependencyGuard {
        @Bean
        public Object aiVectorStoreMilvusMissingDependencyGuard() {
            throw new IllegalStateException(
                    "[spring.ai.custom] vector-store.type=milvus 需要引入 milvus-sdk-java 依赖（io.milvus:milvus-sdk-java）");
        }
    }

    /**
     * Prompt 模板注册表：支持模板版本化与 AB 实验加权路由。
     * <p>自动注册 yml 中 spring.ai.custom.templates 配置的模板（默认版本、权重 1.0）；
     * 业务方可声明 {@link PromptTemplate} Bean 注册多版本模板用于 AB 实验。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiPromptTemplateRegistry.class)
    public AiPromptTemplateRegistry aiPromptTemplateRegistry(AiCustomProperties properties,
                                                             ObjectProvider<PromptTemplate> customTemplates) {
        AiPromptTemplateRegistry registry = new AiPromptTemplateRegistry();
        // 1. 注册 yml 配置的简单模板（默认版本）
        registry.registerFromSimpleMap(properties.getTemplates());
        // 2. 注册业务方声明的 PromptTemplate Bean（支持多版本 + AB 权重）
        customTemplates.orderedStream().forEach(registry::register);
        return registry;
    }

    /**
     * AI 安全服务：提供 PII 脱敏与越狱/提示注入拦截能力。
     * <p>由 spring.ai.custom.security.* 配置控制开关，默认关闭脱敏与拦截，仅保留审计日志。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiSecurityService.class)
    public AiSecurityService aiSecurityService(AiCustomProperties properties) {
        return new AiSecurityService(properties.getSecurity());
    }

    /**
     * AI 工具注册表（function calling 场景）：自动发现业务方注册的全部 {@link AiTool} Bean。
     * <p>业务方实现 {@link AiTool} 接口并注册为 Bean 即可被自动发现，
     * 无需修改此自动配置类（遵循"新增厂商/工具无需修改 starter"的项目约束）。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiToolRegistry.class)
    public AiToolRegistry aiToolRegistry(ObjectProvider<AiTool> customTools) {
        AiToolRegistry registry = new AiToolRegistry();
        customTools.orderedStream().forEach(registry::register);
        if (registry.isEmpty()) {
            log.info("[AI-AGENT] 未检测到 AiTool Bean，AiToolRegistry 为空（如需 function calling 请实现 AiTool 接口并注册 Bean）");
        } else {
            log.info("[AI-AGENT] 已注册工具数量: {}", registry.size());
        }
        return registry;
    }

    /**
     * AI Agent 执行器（function calling 循环编排）：
     * chat → parse tool_calls → execute each tool → append results → re-chat → done。
     * <p>依赖 {@link AiClient}（主客户端）和 {@link AiToolRegistry}，
     * 最大迭代次数由 {@code spring.ai.custom.agent.max-iterations} 配置控制（默认 10，可在调用时覆盖）。</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiAgentExecutor.class)
    public AiAgentExecutor aiAgentExecutor(AiClient aiClient,
                                           AiToolRegistry aiToolRegistry,
                                           AiCustomProperties properties,
                                           AiHistoryRepository historyRepository,
                                           AiSecurityService aiSecurityService,
                                           ObjectProvider<ObjectMapper> objectMapper) {
        int maxIterations = properties.getAgent() != null
                ? properties.getAgent().getMaxIterations()
                : AiAgentExecutor.DEFAULT_MAX_ITERATIONS;
        int toolTimeout = properties.getAgent() != null
                ? properties.getAgent().getToolTimeout()
                : 0;
        int maxContextTokens = properties.getAgent() != null
                ? properties.getAgent().getMaxContextTokens()
                : 0;
        int toolPoolMaxThreads = properties.getAgent() != null
                ? properties.getAgent().getToolPoolMaxThreads()
                : 10;
        String instanceName = properties.getAgent() != null
                ? properties.getAgent().getInstanceName()
                : "aiAgentExecutor";
        int toolJoinTimeout = properties.getAgent() != null
                ? properties.getAgent().getToolJoinTimeout()
                : 0;
        return new AiAgentExecutor(aiClient, aiToolRegistry,
                objectMapper.getIfAvailable(ObjectMapper::new),
                historyRepository, maxIterations, toolTimeout,
                aiSecurityService, maxContextTokens, toolPoolMaxThreads,
                instanceName, toolJoinTimeout);
    }

    /**
     * 主客户端：全局配置构建的默认 AiClient，业务方注入此接口使用
     * <p>适配器从注册表按 provider 配置解析（含自定义厂商）；
     * 业务方自定义 AiClient Bean 时，此默认实现不会创建</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiClient.class)
    public AiClient aiClient(AiProviderAdapterRegistry adapterRegistry,
                             AiCustomProperties properties,
                             CloseableHttpClient aiHttpClient,
                             AiHistoryRepository aiHistoryRepository,
                             ObjectProvider<AiRequestInterceptor> interceptors,
                             ObjectProvider<AiEmbeddingAdapter> embeddingAdapter,
                             ObjectProvider<ObjectMapper> objectMapper,
                             AiPromptTemplateRegistry aiPromptTemplateRegistry,
                             AiSecurityService aiSecurityService) {
        AiProviderAdapter adapter = adapterRegistry.getAdapter(properties.getProvider());
        AiEmbeddingAdapter embedding = embeddingAdapter.getIfAvailable();
        if (embedding == null) {
            embedding = AiClientFactory.createEmbeddingAdapter(properties);
        }
        return new DefaultAiClient(adapter, embedding, properties, aiHttpClient, aiHistoryRepository,
                interceptors.orderedStream().collect(Collectors.toList()),
                objectMapper.getIfAvailable(ObjectMapper::new), aiPromptTemplateRegistry, aiSecurityService);
    }

    /**
     * 多实例注册表：包含 default 主客户端 + instances 配置的全部实例，
     * 业务方可注入 {@link AiClientRegistry} 按名称动态选择客户端
     * <p>每个实例可配置不同 provider（含自定义厂商），适配器同样从注册表解析</p>
     */
    @Bean
    @ConditionalOnMissingBean(AiClientRegistry.class)
    public AiClientRegistry aiClientRegistry(AiClient aiClient,
                                             AiProviderAdapterRegistry adapterRegistry,
                                             AiCustomProperties properties,
                                             CloseableHttpClient aiHttpClient,
                                             AiHistoryRepository aiHistoryRepository,
                                             ObjectProvider<AiRequestInterceptor> interceptors,
                                             ObjectProvider<ObjectMapper> objectMapper,
                                             AiPromptTemplateRegistry aiPromptTemplateRegistry,
                                             AiSecurityService aiSecurityService) {
        Map<String, AiClient> instances = new LinkedHashMap<>();
        if (properties.getInstances() != null && !properties.getInstances().isEmpty()) {
            List<AiRequestInterceptor> interceptorList = interceptors.orderedStream().collect(Collectors.toList());
            ObjectMapper mapper = objectMapper.getIfAvailable(ObjectMapper::new);
            properties.getInstances().forEach((name, instanceProps) -> {
                if (name == null || name.trim().isEmpty()) {
                    throw new IllegalStateException("[spring.ai.custom] 多实例配置错误: 实例名不能为空");
                }
                if (AiClientRegistry.DEFAULT_CLIENT_NAME.equals(name)) {
                    throw new IllegalStateException(
                            "[spring.ai.custom] 多实例配置错误: 实例名 '" + name + "' 为保留名称，请更换");
                }
                // 实例配置合并全局配置后独立创建客户端（适配器按实例 provider 从注册表解析）
                AiCustomProperties merged = instanceProps.mergeTo(properties);
                AiProviderAdapter instanceAdapter = adapterRegistry.getAdapter(merged.getProvider());
                instances.put(name, AiClientFactory.create(merged, instanceAdapter, aiHttpClient,
                        aiHistoryRepository, interceptorList, mapper, aiPromptTemplateRegistry, aiSecurityService));
                log.info("[AI] 多实例已注册: name={}, provider={}, model={}",
                        name, merged.getProvider(), merged.getModelName());
            });
        }
        return new DefaultAiClientRegistry(aiClient, instances);
    }

    /**
     * 嵌入适配器：仅当配置了 embedding.model-name 时创建（未配置时返回条件不成立）
     * <p>业务方可自定义 {@link AiEmbeddingAdapter} Bean 覆盖默认实现</p>
     */
    @Bean
    @ConditionalOnProperty(prefix = "spring.ai.custom.embedding", name = "model-name", matchIfMissing = false)
    @ConditionalOnMissingBean(AiEmbeddingAdapter.class)
    public AiEmbeddingAdapter aiEmbeddingAdapter(AiCustomProperties properties) {
        return AiClientFactory.createEmbeddingAdapter(properties);
    }

    /**
     * 健康检查配置：仅当项目引入 spring-boot-starter-actuator 时生效
     * <p>适配器从注册表按 provider 配置解析（含自定义厂商）</p>
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.actuate.health.HealthIndicator")
    static class AiHealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(AiHealthIndicator.class)
        public AiHealthIndicator aiHealthIndicator(AiProviderAdapterRegistry adapterRegistry,
                                                   AiCustomProperties properties,
                                                   CloseableHttpClient aiHttpClient) {
            return new AiHealthIndicator(adapterRegistry.getAdapter(properties.getProvider()),
                    properties, aiHttpClient);
        }
    }

    /**
     * Redis 会话历史配置：history.type=redis 且 classpath 存在 spring-data-redis 时生效
     * <p>使用前请引入 spring-boot-starter-data-redis 并配置 Redis 连接</p>
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "spring.ai.custom.history", name = "type",
            havingValue = "redis", matchIfMissing = false)
    static class AiRedisHistoryConfiguration {

        @Bean
        @ConditionalOnMissingBean(AiHistoryRepository.class)
        public AiHistoryRepository redisAiHistoryRepository(AiCustomProperties properties,
                                                            ObjectProvider<StringRedisTemplate> redisTemplate) {
            StringRedisTemplate template = redisTemplate.getIfAvailable();
            if (template == null) {
                throw new IllegalStateException(
                        "[spring.ai.custom] history.type=redis 需要引入 spring-boot-starter-data-redis 并配置 Redis 连接");
            }
            return new RedisAiHistoryRepository(template, properties);
        }
    }

    /**
     * Redis 快速失败守卫：history.type=redis 但 classpath 缺少 spring-data-redis 时，
     * 启动即报出明确的依赖缺失错误（与 AiRedisHistoryConfiguration 互斥）
     */
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "spring.ai.custom.history", name = "type",
            havingValue = "redis", matchIfMissing = false)
    static class AiRedisHistoryMissingDependencyGuard {

        @Bean
        public Object aiRedisHistoryMissingDependencyGuard() {
            throw new IllegalStateException(
                    "[spring.ai.custom] history.type=redis 需要引入 spring-boot-starter-data-redis 依赖");
        }
    }

    /**
     * Agent 便捷入口 Bean：提供 {@code chatAsAgent(prompt)} 简化调用，
     * 等价于注入 {@link AiAgentExecutor} 后调用 {@code agentExecutor.chat(prompt)}。
     * 当业务方自定义 {@link AiAgentExecutor} Bean 时，此 Bean 不创建。
     */
    @Bean
    @ConditionalOnMissingBean(name = "agentChat")
    @ConditionalOnBean(AiAgentExecutor.class)
    public Function<String, String> agentChat(AiAgentExecutor agentExecutor) {
        return agentExecutor::chat;
    }
}
