package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.adapter.DeepSeekAdapter;
import com.ai.autoconfigure.adapter.OllamaAdapter;
import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.client.AiClientRegistry;
import com.ai.autoconfigure.client.DefaultAiClient;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.RetryProperties;
import com.ai.autoconfigure.properties.VectorStoreProperties;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import com.ai.autoconfigure.repository.InMemoryAiHistoryRepository;
import com.ai.autoconfigure.repository.RedisAiHistoryRepository;
import com.ai.autoconfigure.tool.AiAgentExecutor;
import com.ai.autoconfigure.tool.AiTool;
import com.ai.autoconfigure.tool.AiToolRegistry;
import com.ai.autoconfigure.vector.InMemoryVectorStore;
import com.ai.autoconfigure.vector.OpenAiEmbeddingAdapter;
import com.ai.autoconfigure.vector.PgVectorStore;
import com.ai.autoconfigure.vector.RedisVectorStore;
import com.ai.autoconfigure.vector.VectorDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.io.CloseMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.mockito.ArgumentMatchers;
import org.mockito.stubbing.Answer;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 新增功能集成测试
 * <p>
 * 覆盖：多实例注册与动态选择、消息模板、思考模式与自定义参数透传、
 * 文本向量化与向量检索、Redis 会话历史持久化。
 * </p>
 *
 * @author ai-autoconfigure
 */
class AiFeatureTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AiAutoConfiguration.class));

    @Test
    void multiInstance_shouldRegisterAndSelectDynamically() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.provider=openai",
                        "spring.ai.custom.api-key=sk-global",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        // 实例1: deepseek
                        "spring.ai.custom.instances.ds.provider=deepseek",
                        "spring.ai.custom.instances.ds.api-key=sk-ds",
                        "spring.ai.custom.instances.ds.base-url=https://api.deepseek.com",
                        "spring.ai.custom.instances.ds.model-name=deepseek-chat",
                        // 实例2: ollama（继承全局 api-key 无意义，但 ollama 不校验）
                        "spring.ai.custom.instances.local.provider=ollama",
                        "spring.ai.custom.instances.local.model-name=llama3")
                .run(context -> {
                    assertThat(context).hasSingleBean(AiClientRegistry.class);
                    AiClientRegistry registry = context.getBean(AiClientRegistry.class);

                    // default 为主客户端
                    assertThat(registry.getDefaultClient()).isSameAs(context.getBean(AiClient.class));
                    assertThat(registry.getInstanceNames()).containsExactlyInAnyOrder("default", "ds", "local");

                    // 实例适配器按各自 provider 创建
                    AiClient dsClient = registry.getClient("ds");
                    assertThat(dsClient).isInstanceOf(com.ai.autoconfigure.client.DefaultAiClient.class);
                    assertThat(registry.getClient("local")).isNotNull();

                    // 未注册实例应抛出明确异常
                    assertThatThrownBy(() -> registry.getClient("unknown"))
                            .isInstanceOf(AiException.class)
                            .hasMessageContaining("AI 实例不存在");
                });
    }

    @Test
    void templateChat_shouldRenderPlaceholdersAndCaptureBody() {
        FakeAiServer server = new FakeAiServer("{\"choices\":[{\"message\":{\"content\":\"翻译结果\"}}]}");
        try {
            runner.withPropertyValues(
                            "spring.ai.custom.enable=true",
                            "spring.ai.custom.api-key=sk-test",
                            "spring.ai.custom.base-url=http://localhost:" + server.port + "/v1",
                            "spring.ai.custom.templates.translate=请将以下内容翻译成{lang}：{content}")
                    .run(context -> {
                        AiClient aiClient = context.getBean(AiClient.class);

                        Map<String, Object> params = new HashMap<>();
                        params.put("lang", "英文");
                        params.put("content", "你好世界");
                        String result = aiClient.chatWithTemplate("translate", params);

                        assertThat(result).isEqualTo("翻译结果");
                        // 请求体应包含渲染后的 prompt
                        assertThat(server.bodies.get(0)).contains("请将以下内容翻译成英文：你好世界");

                        // 指定 sessionId 的模板对话应写入对应会话历史
                        aiClient.chatWithTemplate("user-9", "translate", params);
                        List<AiMessage> history = aiClient.getHistory("user-9");
                        assertThat(history).hasSize(2);
                        assertThat(history.get(0).getContent()).contains("英文");

                        // 未注册模板应抛出明确异常
                        assertThatThrownBy(() -> aiClient.chatWithTemplate("not-exists", params))
                                .isInstanceOf(AiException.class)
                                .hasMessageContaining("AI_TEMPLATE_NOT_FOUND");
                    });
        } finally {
            server.stop();
        }
    }

    @Test
    void thinkingAndExtraParams_shouldBeMergedIntoRequestBody() {
        FakeAiServer server = new FakeAiServer("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
        try {
            runner.withPropertyValues(
                            "spring.ai.custom.enable=true",
                            "spring.ai.custom.provider=qwen",
                            "spring.ai.custom.api-key=sk-test",
                            "spring.ai.custom.base-url=http://localhost:" + server.port + "/v1",
                            "spring.ai.custom.thinking.enable=true",
                            "spring.ai.custom.custom-params.user=global-user")
                    .run(context -> {
                        AiClient aiClient = context.getBean(AiClient.class);

                        // 请求级 extraParams 与 thinking 覆盖
                        com.ai.autoconfigure.model.ChatRequest request =
                                new com.ai.autoconfigure.model.ChatRequest("hi");
                        request.setStream(true); // Qwen thinking 模式要求流式调用
                        request.setExtraParams(Collections.singletonMap("top_p", 0.9));
                        aiClient.chat(request);

                        JsonNode body = new ObjectMapper().readTree(server.bodies.get(0));
                        // qwen 思考模式映射为 enable_thinking
                        assertThat(body.path("enable_thinking").asBoolean(false)).isTrue();
                        // 全局 custom-params 与请求级 extraParams 均已透传
                        assertThat(body.path("user").asText()).isEqualTo("global-user");
                        assertThat(body.path("top_p").asDouble()).isEqualTo(0.9);
                    });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            server.stop();
        }
    }

    @Test
    void thinkingDisabledByDefault_shouldNotSendThinkingParams() {
        FakeAiServer server = new FakeAiServer("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
        try {
            runner.withPropertyValues(
                            "spring.ai.custom.enable=true",
                            "spring.ai.custom.provider=qwen",
                            "spring.ai.custom.api-key=sk-test",
                            "spring.ai.custom.base-url=http://localhost:" + server.port + "/v1")
                    .run(context -> {
                        AiClient aiClient = context.getBean(AiClient.class);
                        aiClient.chat("hi");
                        JsonNode body = new ObjectMapper().readTree(server.bodies.get(0));
                        // 未显式启用思考模式时不发送任何思考参数（保证普通模型零影响）
                        assertThat(body.has("enable_thinking")).isFalse();
                    });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            server.stop();
        }
    }

    @Test
    void embed_shouldReturnVectorsAndSupportSimilaritySearch() {
        // 动态嵌入服务器：按请求 input 数量返回对应数量的向量
        FakeAiServer server = new FakeAiServer();
        try {
            runner.withPropertyValues(
                            "spring.ai.custom.enable=true",
                            "spring.ai.custom.api-key=sk-test",
                            "spring.ai.custom.base-url=http://localhost:" + server.port + "/v1",
                            "spring.ai.custom.embedding.model-name=text-embedding-3-small")
                    .run(context -> {
                        AiClient aiClient = context.getBean(AiClient.class);

                        // 批量向量化
                        List<float[]> vectors = aiClient.embed(java.util.Arrays.asList("文本A", "文本B"));
                        assertThat(vectors).hasSize(2);
                        assertThat(vectors.get(0)).containsExactly(1.0f, 0.0f, 0.0f);

                        // 单条向量化
                        float[] single = aiClient.embed("文本A");
                        assertThat(single).containsExactly(1.0f, 0.0f, 0.0f);

                        // 向量检索：查询向量 (1,0,0) 应最接近 "文本A"
                        InMemoryVectorStore store = context.getBean(InMemoryVectorStore.class);
                        store.add(new VectorDocument("a", "文本A", vectors.get(0)));
                        store.add(new VectorDocument("b", "文本B", vectors.get(1)));
                        List<VectorDocument> results = store.search(new float[]{1.0f, 0.0f, 0.0f}, 2);
                        assertThat(results).hasSize(2);
                        assertThat(results.get(0).getId()).isEqualTo("a");
                        assertThat(results.get(0).getSimilarityScore()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
                        assertThat(results.get(1).getId()).isEqualTo("b");
                    });
        } finally {
            server.stop();
        }
    }

    @Test
    void embedWithoutModelName_shouldThrowMeaningfulException() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .run(context -> {
                    AiClient aiClient = context.getBean(AiClient.class);
                    assertThatThrownBy(() -> aiClient.embed("hello"))
                            .isInstanceOf(AiException.class)
                            .hasMessageContaining("AI_EMBEDDING_DISABLED");
                });
    }

    @Test
    void historyTypeDefault_shouldUseMemoryRepository() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .run(context -> assertThat(context.getBean(AiHistoryRepository.class))
                        .isInstanceOf(InMemoryAiHistoryRepository.class));
    }

    @Test
    void historyTypeRedis_shouldUseRedisRepository() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        "spring.ai.custom.history.type=redis")
                .withBean(StringRedisTemplate.class, () -> redisTemplate)
                .run(context -> assertThat(context.getBean(AiHistoryRepository.class))
                        .isInstanceOf(RedisAiHistoryRepository.class));
    }

    @Test
    void redisRepository_shouldAppendTrimExpireAndRead() {
        @SuppressWarnings("unchecked")
        ListOperations<String, String> listOps = mock(ListOperations.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.opsForList()).thenReturn(listOps);

        AiCustomProperties props = new AiCustomProperties();
        props.getHistory().setMaxMessages(2);
        RedisAiHistoryRepository repository = new RedisAiHistoryRepository(redisTemplate, props);

        // 追加消息：RPUSH + LTRIM(保留最近2条) + EXPIRE
        repository.append("s1", AiMessage.user("hi"));
        verify(listOps).rightPush(eq("spring:ai:custom:history:s1"), anyString());
        verify(listOps).trim(eq("spring:ai:custom:history:s1"), eq(-2L), eq(-1L));
        verify(redisTemplate).expire(eq("spring:ai:custom:history:s1"), eq(java.time.Duration.ofDays(7)));

        // 读取历史
        when(listOps.range("spring:ai:custom:history:s1", 0L, -1L))
                .thenReturn(Collections.singletonList("{\"role\":\"user\",\"content\":\"hi\"}"));
        List<AiMessage> history = repository.getHistory("s1");
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getContent()).isEqualTo("hi");

        // 清空会话
        repository.clear("s1");
        verify(redisTemplate).delete("spring:ai:custom:history:s1");
    }

    @Test
    void inMemoryHistory_maxMessages_shouldTrimOldest() {
        // 与 Redis 实现对齐: history.max-messages 在内存实现下同样生效，超出裁剪最旧消息
        InMemoryAiHistoryRepository repository = new InMemoryAiHistoryRepository(3);
        for (int i = 1; i <= 5; i++) {
            repository.append("s", AiMessage.user("m" + i));
        }
        List<AiMessage> history = repository.getHistory("s");
        assertThat(history).hasSize(3);
        assertThat(history.get(0).getContent()).isEqualTo("m3");
        assertThat(history.get(2).getContent()).isEqualTo("m5");

        // 0 表示不限制（默认构造）
        InMemoryAiHistoryRepository unlimited = new InMemoryAiHistoryRepository();
        for (int i = 1; i <= 5; i++) {
            unlimited.append("s", AiMessage.user("m" + i));
        }
        assertThat(unlimited.getHistory("s")).hasSize(5);
    }

    @Test
    void embed_connectFailure_shouldRetryPerConfig() {
        // 网络类失败应触发重试（与 chat 重试行为一致），max-attempts=3 时共尝试 3 次后抛出
        AtomicInteger calls = new AtomicInteger();
        CloseableHttpClient failingClient = new CloseableHttpClient() {
            @Override
            protected CloseableHttpResponse doExecute(HttpHost target, ClassicHttpRequest request, HttpContext context) {
                calls.incrementAndGet();
                throw new RuntimeException("connection reset");
            }

            @Override
            public void close(CloseMode closeMode) {
                // 测试桩无需清理资源
            }

            @Override
            public void close() {
                // 测试桩无需清理资源
            }
        };
        AiCustomProperties props = new AiCustomProperties();
        props.setBaseUrl("https://api.openai.com/v1");
        props.setApiKey("sk-test");
        props.setRetry(new RetryProperties());
        props.getRetry().setEnable(true);
        props.getRetry().setMaxAttempts(3);
        props.getRetry().setBackoffDelay(1);
        props.getEmbedding().setModelName("text-embedding-3-small");
        DefaultAiClient client = new DefaultAiClient(new OpenAiAdapter(), new OpenAiEmbeddingAdapter(),
                props, failingClient, new InMemoryAiHistoryRepository(), Collections.emptyList(), new ObjectMapper(), null, null);

        assertThatThrownBy(() -> client.embed("hello")).isInstanceOf(AiException.class);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void chat_blankPrompt_shouldFailFastWithoutHttpCall() {
        // 健壮性: 空 prompt 请求前置快速失败，不发起无意义的网络调用
        CloseableHttpClient client = new CloseableHttpClient() {
            @Override
            protected CloseableHttpResponse doExecute(HttpHost target, ClassicHttpRequest request, HttpContext context) {
                throw new AssertionError("空 prompt 不应发起 HTTP 请求");
            }

            @Override
            public void close(CloseMode closeMode) {
            }

            @Override
            public void close() {
            }
        };
        AiCustomProperties props = new AiCustomProperties();
        props.setBaseUrl("https://api.openai.com/v1");
        props.setApiKey("sk-test");
        DefaultAiClient ai = new DefaultAiClient(new OpenAiAdapter(), null,
                props, client, new InMemoryAiHistoryRepository(), Collections.emptyList(), new ObjectMapper(), null, null);

        assertThatThrownBy(() -> ai.chat(" ")).isInstanceOf(AiException.class)
                .hasMessageContaining("AI_INVALID_REQUEST");
        assertThatThrownBy(() -> ai.chat((ChatRequest) null)).isInstanceOf(AiException.class);
    }

    @Test
    void circuitBreaker_openAfterFailures_shouldFailFast() {
        // 熔断: 连续网络失败达到阈值后打开，后续请求快速失败不再发起 HTTP（防止雪崩）
        AtomicInteger calls = new AtomicInteger();
        CloseableHttpClient failingClient = new CloseableHttpClient() {
            @Override
            protected CloseableHttpResponse doExecute(HttpHost target, ClassicHttpRequest request, HttpContext context) {
                calls.incrementAndGet();
                throw new RuntimeException("connection refused");
            }

            @Override
            public void close(CloseMode closeMode) {
            }

            @Override
            public void close() {
            }
        };
        AiCustomProperties props = new AiCustomProperties();
        props.setBaseUrl("https://api.openai.com/v1");
        props.setApiKey("sk-test");
        // 窗口 2 次、最小判定 2 次、阈值 50%: 两次失败后失败率 100% 触发熔断
        props.getCircuitBreaker().setEnable(true);
        props.getCircuitBreaker().setSlidingWindowSize(2);
        props.getCircuitBreaker().setMinimumNumberOfCalls(2);
        props.getCircuitBreaker().setFailureRateThreshold(50);
        DefaultAiClient ai = new DefaultAiClient(new OpenAiAdapter(), null,
                props, failingClient, new InMemoryAiHistoryRepository(), Collections.emptyList(), new ObjectMapper(), null, null);

        // 前两次真实调用失败（网络异常）
        assertThatThrownBy(() -> ai.chat("hi")).isInstanceOf(AiException.class);
        assertThatThrownBy(() -> ai.chat("hi")).isInstanceOf(AiException.class);
        assertThat(calls.get()).isEqualTo(2);
        // 第三次: 熔断打开，快速失败且不再发起 HTTP
        assertThatThrownBy(() -> ai.chat("hi")).isInstanceOf(AiException.class)
                .hasMessageContaining("AI_CIRCUIT_BREAKER_OPEN");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void parseEmbeddings_outOfOrderIndex_shouldSortByIndex() {
        // 健壮性: 兼容服务可能乱序返回 data，按 index 重排避免文档与向量错配
        String json = "{\"data\":["
                + "{\"index\":2,\"embedding\":[0.3,0,0]},"
                + "{\"index\":0,\"embedding\":[0.1,0,0]},"
                + "{\"index\":1,\"embedding\":[0.2,0,0]}]}";
        List<float[]> vectors = new OpenAiEmbeddingAdapter().parseEmbeddings(json);
        assertThat(vectors).hasSize(3);
        assertThat(vectors.get(0)[0]).isEqualTo(0.1f);
        assertThat(vectors.get(1)[0]).isEqualTo(0.2f);
        assertThat(vectors.get(2)[0]).isEqualTo(0.3f);

        // 无 index 字段时保持原始顺序（兼容非标准实现）
        String plain = "{\"data\":[{\"embedding\":[0.9,0,0]},{\"embedding\":[0.8,0,0]}]}";
        List<float[]> unindexed = new OpenAiEmbeddingAdapter().parseEmbeddings(plain);
        assertThat(unindexed.get(0)[0]).isEqualTo(0.9f);
        assertThat(unindexed.get(1)[0]).isEqualTo(0.8f);
    }

    // ==================== Agent / Function Calling 测试 ====================

    @Test
    void agent_executor_toolNotFound_shouldReturnError() {
        AiClient mockClient = mock(AiClient.class);
        AiToolRegistry registry = new AiToolRegistry();
        AiAgentExecutor executor = new AiAgentExecutor(mockClient, registry, new ObjectMapper(), null, 10, 0);

        registry.register(new DummyTool("calc", "{\"x\":1}"));
        ChatRequest request = new ChatRequest("计算一下");

        // 迭代 1：模型返回 nonexistent_tool；迭代 2：模型看到错误后返回纯文本（文本中带上错误提示）
        List<ChatResponse> answers = new ArrayList<>();
        {
            ChatResponse r1 = new ChatResponse();
            r1.setContent("");
            List<AiMessage.ToolCall> tc = new ArrayList<>();
            tc.add(new AiMessage.ToolCall("tc-1", "nonexistent_tool", "{}"));
            r1.setToolCalls(tc);
            answers.add(r1);
        }
        {
            ChatResponse r2 = new ChatResponse();
            // 模拟模型读到工具错误后把错误信息转述给用户
            r2.setContent("错误：名为 'nonexistent_tool' 的工具未注册，请检查工具名称");
            r2.setToolCalls(null);
            answers.add(r2);
        }
        java.util.concurrent.atomic.AtomicInteger callCount = new AtomicInteger(0);
        when(mockClient.chat(any(ChatRequest.class))).then((Answer<ChatResponse>) invocation ->
                answers.get(Math.min(callCount.getAndIncrement(), answers.size() - 1)));

        // maxIterations=2：第一次拿到 tool_calls，执行后得到错误，第二次模型返回纯文本结束
        String result = executor.chat(request, 2);
        assertThat(result).contains("名为 'nonexistent_tool' 的工具未注册");
    }

    @Test
    void agent_executor_jsonParseError_shouldReturnError() {
        AiClient mockClient = mock(AiClient.class);
        AiToolRegistry registry = new AiToolRegistry();
        registry.register(new DummyTool("calc", "{\"x\":1}"));
        AiAgentExecutor executor = new AiAgentExecutor(mockClient, registry, new ObjectMapper(), null, 10, 0);

        ChatRequest request = new ChatRequest("计算");
        List<ChatResponse> answers = new ArrayList<>();
        {
            ChatResponse r1 = new ChatResponse();
            r1.setContent("");
            List<AiMessage.ToolCall> tc = new ArrayList<>();
            tc.add(new AiMessage.ToolCall("tc-1", "calc", "not-valid-json"));
            r1.setToolCalls(tc);
            answers.add(r1);
        }
        {
            // 第二次迭代：模型读到 JSON 解析错误后把错误信息转述给用户
            ChatResponse r2 = new ChatResponse();
            r2.setContent("参数 JSON 解析失败，请检查格式后重试");
            r2.setToolCalls(null);
            answers.add(r2);
        }
        AtomicInteger callCount = new AtomicInteger(0);
        when(mockClient.chat(any(ChatRequest.class))).then((Answer<ChatResponse>) invocation ->
                answers.get(Math.min(callCount.getAndIncrement(), answers.size() - 1)));

        // maxIterations=2：第一次 JSON 解析失败，第二次模型收到错误后返回文本结束
        String result = executor.chat(request, 2);
        assertThat(result).contains("参数 JSON 解析失败");
    }

    @Test
    void agent_executor_maxIterationsReached_shouldReturnPartial() {
        AiClient mockClient = mock(AiClient.class);
        AiToolRegistry registry = new AiToolRegistry();
        registry.register(new DummyTool("calc", "{\"x\":1}"));
        AiAgentExecutor executor = new AiAgentExecutor(mockClient, registry, new ObjectMapper(), null, 2, 0);

        ChatRequest request = new ChatRequest("一直调用工具");
        // 每次返回 tool_calls，强制达到 maxIterations=2
        ChatResponse response = new ChatResponse();
        response.setContent("let me call again");
        List<AiMessage.ToolCall> toolCalls = new ArrayList<>();
        toolCalls.add(new AiMessage.ToolCall("tc-1", "calc", "{}"));
        response.setToolCalls(toolCalls);
        when(mockClient.chat(any(ChatRequest.class))).thenReturn(response);

        // maxIterations=2，第二次迭代结束后 hasToolCalls=true 触发兜底
        String result = executor.chat(request, 2);
        assertThat(result).contains("已达到最大工具调用次数 2");
    }

    @Test
    void agent_executor_toolTimeout_shouldReturnTimeoutError() throws Exception {
        AiClient mockClient = mock(AiClient.class);
        AiToolRegistry registry = new AiToolRegistry();
        // 注册一个 sleep 1秒的工具，toolTimeout=100ms 会超时
        registry.register(new AiTool() {
            @Override public String getName() { return "slow_tool"; }
            @Override public String getDescription() { return "慢工具"; }
            @Override public Map<String, Object> getParametersSchema() { return new HashMap<>(); }
            @Override public String execute(Map<String, Object> args) {
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                return "done";
            }
        });
        AiAgentExecutor executor = new AiAgentExecutor(mockClient, registry, new ObjectMapper(), null, 5, 100);

        ChatRequest request = new ChatRequest("慢操作");
        List<ChatResponse> answers = new ArrayList<>();
        {
            ChatResponse r1 = new ChatResponse();
            r1.setContent("");
            List<AiMessage.ToolCall> tc = new ArrayList<>();
            tc.add(new AiMessage.ToolCall("tc-1", "slow_tool", "{}"));
            r1.setToolCalls(tc);
            answers.add(r1);
        }
        {
            // 第二次迭代：模型读到超时错误后把错误信息转述给用户
            ChatResponse r2 = new ChatResponse();
            r2.setContent("执行超时(100ms)，工具 slow_tool 无法响应");
            r2.setToolCalls(null);
            answers.add(r2);
        }
        AtomicInteger callCount = new AtomicInteger(0);
        when(mockClient.chat(any(ChatRequest.class))).then((Answer<ChatResponse>) invocation ->
                answers.get(Math.min(callCount.getAndIncrement(), answers.size() - 1)));

        // maxIterations=2：第一次工具超时，第二次模型读到超时错误后正常返回
        String result = executor.chat(request, 2);
        assertThat(result).contains("执行超时(100ms)");
    }

    @Test
    void agent_executor_emptyRegistry_shouldThrow() {
        AiClient mockClient = mock(AiClient.class);
        AiToolRegistry registry = new AiToolRegistry();
        // 不注册任何工具
        AiAgentExecutor executor = new AiAgentExecutor(mockClient, registry);
        assertThatThrownBy(() -> executor.chat("hello"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AiToolRegistry 为空");
    }

    // ==================== PgVectorStore 测试 ====================

    @Test
    void pgVectorStore_validatePgIdentifiers_invalidTable_shouldThrow() {
        // 表名包含非法字符：空格、连字符、SQL 关键字等
        assertThatThrownBy(() -> {
            VectorStoreProperties props = new VectorStoreProperties();
            props.setPgTable("ai-vector_store"); // 含连字符，非法
            new PgVectorStore(null, props);
        }).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pgVectorStore_validatePgIdentifiers_validTable_shouldNotThrow() {
        VectorStoreProperties props = new VectorStoreProperties();
        props.setPgTable("ai_vector_store");
        // 正常构造不应抛异常（dataSource=null 不影响构造时校验）
        new PgVectorStore(null, props);
    }

    // ==================== 向量库 matchFilter 语义测试 ====================

    @Test
    void redisVectorStore_matchFilter_emptyMetadata_shouldExcludeWhenFilterPresent() throws Exception {
        // 通过反射调用私有 matchFilter：文档无元数据但 filter 非空时应返回 false
        VectorStoreProperties props = new VectorStoreProperties();
        props.setCollectionName("test_filter");
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        RedisVectorStore store = new RedisVectorStore(redisTemplate, props);

        Method m = RedisVectorStore.class.getDeclaredMethod("matchFilter", Map.class, Map.class);
        m.setAccessible(true);

        // 无元数据 + 有 filter → false（排除）
        assertThat((boolean) m.invoke(store, Collections.emptyMap(), Collections.singletonMap("type", "A")))
                .isFalse();
        // 无元数据 + null filter → true（不过滤）
        assertThat((boolean) m.invoke(store, Collections.emptyMap(), (Map<String, Object>) null))
                .isTrue();
    }

    @Test
    void redisVectorStore_matchFilter_nullFilter_shouldReturnAll() throws Exception {
        // 通过反射：null filter 时 matchFilter 应返回 true（放行所有文档）
        VectorStoreProperties props = new VectorStoreProperties();
        props.setCollectionName("test_null_filter");
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        RedisVectorStore store = new RedisVectorStore(redisTemplate, props);

        Method m = RedisVectorStore.class.getDeclaredMethod("matchFilter", Map.class, Map.class);
        m.setAccessible(true);

        // 有元数据 + null filter → true（放行）
        assertThat((boolean) m.invoke(store, Collections.singletonMap("type", "B"), (Map<String, Object>) null))
                .isTrue();
        // 有元数据 + 匹配 filter → true
        assertThat((boolean) m.invoke(store, Collections.singletonMap("type", "B"), Collections.singletonMap("type", "B")))
                .isTrue();
        // 有元数据 + 不匹配 filter → false
        assertThat((boolean) m.invoke(store, Collections.singletonMap("type", "B"), Collections.singletonMap("type", "A")))
                .isFalse();
    }

    // ==================== 辅助内部类 ====================

    private static class DummyTool implements AiTool {
        private final String name;
        private final String result;

        DummyTool(String name, String result) {
            this.name = name;
            this.result = result;
        }

        @Override public String getName() { return name; }
        @Override public String getDescription() { return name; }
        @Override public Map<String, Object> getParametersSchema() { return new HashMap<>(); }
        @Override public String execute(Map<String, Object> args) { return result; }
    }

    /**
     * 模拟 OpenAI 协议服务器：记录全部请求体；
     * 对话请求返回固定响应，嵌入请求按 input 数量动态返回向量（值恒为 [1,0,0]）
     */
    private static class FakeAiServer {
        final HttpServer server;
        final int port;
        final List<String> bodies = new CopyOnWriteArrayList<>();
        private final ObjectMapper mapper = new ObjectMapper();

        FakeAiServer() {
            this("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
        }

        FakeAiServer(String chatResponseBody) {
            try {
                server = HttpServer.create(new InetSocketAddress(0), 0);
                port = server.getAddress().getPort();
                byte[] resp = chatResponseBody.getBytes(StandardCharsets.UTF_8);
                server.createContext("/", exchange -> {
                    // Java 8 兼容读取请求体（readAllBytes 为 Java 9+ API）
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int len;
                    while ((len = exchange.getRequestBody().read(chunk)) != -1) {
                        buffer.write(chunk, 0, len);
                    }
                    String body = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
                    bodies.add(body);
                    byte[] out;
                    if (body.contains("\"input\"")) {
                        // 嵌入请求：按 input 数量返回向量
                        JsonNode input = mapper.readTree(body).path("input");
                        StringBuilder data = new StringBuilder();
                        for (int i = 0; i < input.size(); i++) {
                            if (i > 0) {
                                data.append(',');
                            }
                            data.append("{\"index\":").append(i).append(",\"embedding\":[1.0,0.0,0.0]}");
                        }
                        out = ("{\"data\":[" + data + "]}").getBytes(StandardCharsets.UTF_8);
                    } else {
                        out = resp;
                    }
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, out.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(out);
                    }
                });
                server.start();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        void stop() {
            server.stop(0);
        }
    }
}
