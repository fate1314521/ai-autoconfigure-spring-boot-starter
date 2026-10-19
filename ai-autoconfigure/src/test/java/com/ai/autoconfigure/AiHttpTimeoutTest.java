package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.client.AiClientFactory;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.repository.InMemoryAiHistoryRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * HTTP 超时与连接池行为测试
 * <p>
 * 基于内置 HttpServer 真实验证超时三层体系与连接链路健壮性：
 * <ul>
 *     <li>responseTimeout：服务端响应缓慢时客户端快速失败（而非无限等待）；</li>
 *     <li>connectionRequestTimeout：并发超过 max-connect 池耗尽时快速失败（约 10 秒），
 *         而非 HttpClient5 默认排队 3 分钟导致请求假死；</li>
 *     <li>池内连接在请求释放后可被后续请求正常复用（连接链路正常）。</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
class AiHttpTimeoutTest {

    private HttpServer server;
    private CloseableHttpClient httpClient;

    @AfterEach
    void tearDown() throws IOException {
        if (httpClient != null) {
            httpClient.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    /** 启动模拟服务：/v1/chat/completions 延迟 delayMillis 后返回标准 OpenAI 响应 */
    private int startSlowServer(long delayMillis) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = ("{\"id\":\"1\",\"model\":\"gpt-4o\",\"choices\":[{\"message\":"
                    + "{\"role\":\"assistant\",\"content\":\"ok\"}}],"
                    + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        return server.getAddress().getPort();
    }

    private AiCustomProperties props(String baseUrl, int timeout, int maxConnect) {
        AiCustomProperties props = new AiCustomProperties();
        props.setProvider("openai");
        props.setApiKey("sk-test");
        props.setBaseUrl(baseUrl);
        props.setModelName("gpt-4o");
        props.setTimeout(timeout);
        props.setMaxConnect(maxConnect);
        return props;
    }

    private AiClient buildClient(AiCustomProperties props) {
        // 经由自动配置 Bean 方法构建客户端（与生产装配一致，含连接池获取超时）
        httpClient = new AiAutoConfiguration().aiHttpClient(props);
        return AiClientFactory.create(props, new OpenAiAdapter(), httpClient,
                new InMemoryAiHistoryRepository(), Collections.emptyList(), new ObjectMapper(), null, null);
    }

    @Test
    void slowResponse_shouldFailFastByResponseTimeout() throws IOException {
        int port = startSlowServer(5000);          // 服务端 5 秒才响应
        AiClient client = buildClient(props("http://localhost:" + port + "/v1", 1000, 5));

        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> client.chat("hi"))
                .isInstanceOf(AiException.class);
        long elapsed = System.currentTimeMillis() - start;

        // responseTimeout=1s：约 1 秒快速失败，而不是等服务端 5 秒
        assertThat(elapsed).isLessThan(4500L);
    }

    @Test
    void poolExhausted_shouldFailFastByConnectionRequestTimeout() throws Exception {
        int port = startSlowServer(13000);         // 服务端 13 秒才响应，长时间占用唯一连接
        AiClient client = buildClient(props("http://localhost:" + port + "/v1", 30000, 1)); // 池容量=1

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            // 请求 A 先占满连接池（池容量 1）
            Future<String> first = executor.submit(() -> client.chat("slow"));

            // 确保 A 已发出并占用连接
            Thread.sleep(800);

            // 请求 B 排队：池耗尽应约 10 秒快速失败，而非默认排队 3 分钟假死
            long start = System.currentTimeMillis();
            assertThatThrownBy(() -> client.chat("queued"))
                    .isInstanceOf(AiException.class);
            long elapsed = System.currentTimeMillis() - start;
            assertThat(elapsed).isBetween(5000L, 20000L);

            // A 最终正常完成，连接释放后链路复用正常
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("ok");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void connectionReuse_shouldServeSequentialRequests() throws IOException {
        int port = startSlowServer(0);             // 正常快速响应
        AiClient client = buildClient(props("http://localhost:" + port + "/v1", 5000, 5));

        // 连续 3 次请求复用池内连接，均正常返回（连接链路正常）
        for (int i = 0; i < 3; i++) {
            assertThat(client.chat("hi")).isEqualTo("ok");
        }
    }

    @Test
    void autoConfiguration_shouldCreateHttpClientBean() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AiAutoConfiguration.class))
                .withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        "spring.ai.custom.timeout=12345",
                        "spring.ai.custom.max-connect=7")
                .run(context -> {
                    // HTTP 客户端 Bean 正常装配且随上下文关闭释放（destroyMethod=close）
                    assertThat(context).hasSingleBean(org.apache.hc.client5.http.impl.classic.CloseableHttpClient.class);
                });
    }
}
