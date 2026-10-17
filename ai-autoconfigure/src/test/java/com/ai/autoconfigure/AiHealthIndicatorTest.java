package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.OllamaAdapter;
import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.health.AiHealthIndicator;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI 健康检查指示器单元测试
 * <p>
 * 基于内置 HttpServer 模拟 AI 服务端，验证真实 HTTP 探测逻辑：
 * <ul>
 *     <li>200 → UP（详情含 provider / baseUrl / model）</li>
 *     <li>非 200（如 401/500）→ DOWN（详情含 status）</li>
 *     <li>连接拒绝/服务不可达 → DOWN（详情含 error，且不向外抛异常）</li>
 *     <li>探测 URL 正确拼接（OpenAI /models、Ollama /api/tags、尾斜杠处理）</li>
 *     <li>探测请求携带鉴权头</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
class AiHealthIndicatorTest {

    private HttpServer server;
    private CloseableHttpClient httpClient;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastAuth = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        httpClient = HttpClients.createDefault();
    }

    @AfterEach
    void tearDown() throws IOException {
        if (httpClient != null) {
            httpClient.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    /** 启动模拟 AI 服务：/models 与 /api/tags 按 statusSupplier 返回状态码 */
    private int startServer(int statusCode) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/models", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "{\"data\":[]}".getBytes();
            exchange.sendResponseHeaders(statusCode, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/api/tags", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            byte[] body = "{\"models\":[]}".getBytes();
            exchange.sendResponseHeaders(statusCode, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server.getAddress().getPort();
    }

    private AiCustomProperties props(String baseUrl, String model) {
        AiCustomProperties props = new AiCustomProperties();
        props.setProvider("openai");
        props.setApiKey("sk-test-key");
        props.setBaseUrl(baseUrl);
        props.setModelName(model);
        return props;
    }

    @Test
    void serviceAvailable_shouldReturnUpWithDetails() throws IOException {
        int port = startServer(200);
        AiCustomProperties props = props("http://localhost:" + port, "gpt-4o");
        AiHealthIndicator indicator = new AiHealthIndicator(new OpenAiAdapter(), props, httpClient);

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails())
                .containsEntry("provider", "openai")
                .containsEntry("model", "gpt-4o")
                .containsEntry("baseUrl", "http://localhost:" + port);
        // 探测路径由适配器提供：OpenAI 兼容为 /models
        assertThat(lastPath.get()).isEqualTo("/models");
        // 探测请求携带鉴权头
        assertThat(lastAuth.get()).isEqualTo("Bearer sk-test-key");
    }

    @Test
    void serviceError_shouldReturnDownWithStatus() throws IOException {
        int port = startServer(500);
        AiCustomProperties props = props("http://localhost:" + port, "gpt-4o");
        AiHealthIndicator indicator = new AiHealthIndicator(new OpenAiAdapter(), props, httpClient);

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("status", 500);
    }

    @Test
    void serviceUnreachable_shouldReturnDownWithoutThrowing() {
        // 使用未监听端口模拟服务不可达
        AiCustomProperties props = props("http://localhost:1", "gpt-4o");
        AiHealthIndicator indicator = new AiHealthIndicator(new OpenAiAdapter(), props, httpClient);

        // Actuator 约定：health() 不抛异常，返回 DOWN
        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsKeys("error", "provider");
    }

    @Test
    void ollama_shouldProbeApiTags() throws IOException {
        int port = startServer(200);
        AiCustomProperties props = props("http://localhost:" + port, "llama3");
        AiHealthIndicator indicator = new AiHealthIndicator(new OllamaAdapter(), props, httpClient);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(lastPath.get()).isEqualTo("/api/tags");
    }

    @Test
    void trailingSlashBaseUrl_shouldBeNormalized() throws IOException {
        int port = startServer(200);
        AiCustomProperties props = props("http://localhost:" + port + "/", "gpt-4o");
        AiHealthIndicator indicator = new AiHealthIndicator(new OpenAiAdapter(), props, httpClient);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        // 尾斜杠被去除，不会出现 //models
        assertThat(lastPath.get()).isEqualTo("/models");
    }
}
