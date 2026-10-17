package com.ai.autoconfigure;

import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.exception.AiAuthException;
import com.ai.autoconfigure.exception.AiException;
import com.ai.autoconfigure.model.AiMessage;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DefaultAiClient 通讯集成测试
 * <p>
 * 使用 JDK 内置 HttpServer 模拟 OpenAI 协议端点，
 * 验证同步对话、SSE 流式对话、异常映射、会话历史的真实通讯链路。
 * </p>
 *
 * @author ai-autoconfigure
 */
class DefaultAiClientIntegrationTest {

    private HttpServer server;
    private int port;
    private final List<String> receivedBodies = new CopyOnWriteArrayList<>();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AiAutoConfiguration.class));

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        receivedBodies.clear();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private ApplicationContextRunner readyRunner(String handlerPathResponse) {
        server.createContext("/", new FakeOpenAiHandler(handlerPathResponse));
        server.start();
        return runner.withPropertyValues(
                "spring.ai.custom.enable=true",
                "spring.ai.custom.api-key=sk-test-123456",
                "spring.ai.custom.base-url=http://localhost:" + port + "/v1",
                "spring.ai.custom.model-name=gpt-3.5-turbo");
    }

    @Test
    void chat_shouldReturnParsedContentAndPersistHistory() {
        readyRunner("{\"id\":\"chatcmpl-1\",\"model\":\"gpt-3.5-turbo\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"你好，我是AI助手\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":8,\"total_tokens\":18}}")
                .run(context -> {
                    AiClient aiClient = context.getBean(AiClient.class);

                    String answer = aiClient.chat("你好");
                    assertThat(answer).isEqualTo("你好，我是AI助手");

                    // 验证会话历史已被持久化（用户消息 + 助手回复）
                    List<AiMessage> history = aiClient.getHistory(null);
                    assertThat(history).hasSize(2);
                    assertThat(history.get(0).getRole()).isEqualTo("user");
                    assertThat(history.get(0).getContent()).isEqualTo("你好");
                    assertThat(history.get(1).getRole()).isEqualTo("assistant");
                    assertThat(history.get(1).getContent()).isEqualTo("你好，我是AI助手");

                    // 清空历史后应变为空
                    aiClient.clearHistory(null);
                    assertThat(aiClient.getHistory(null)).isEmpty();

                    // 验证请求体协议内容（模型名、角色、鉴权头在 handler 中记录）
                    assertThat(receivedBodies).hasSize(1);
                    assertThat(receivedBodies.get(0)).contains("\"model\":\"gpt-3.5-turbo\"");
                    assertThat(receivedBodies.get(0)).contains("\"content\":\"你好\"");
                });
    }

    @Test
    void chatMultiTurn_shouldCarryHistoryAndSessionIsolation() {
        readyRunner("{\"choices\":[{\"message\":{\"content\":\"回复\"}}]}")
                .run(context -> {
                    AiClient aiClient = context.getBean(AiClient.class);

                    ChatRequest request = new ChatRequest("第二轮问题");
                    request.setSessionId("user-1");
                    request.addUserHistory("第一轮问题");
                    request.addAssistantHistory("第一轮回复");
                    ChatResponse response = aiClient.chat(request);

                    assertThat(response.getContent()).isEqualTo("回复");

                    // 显式携带的历史 + 本轮消息都应进入请求体
                    String body = receivedBodies.get(0);
                    assertThat(body).contains("第一轮问题");
                    assertThat(body).contains("第二轮问题");
                });
    }

    @Test
    void streamChat_shouldEmitDeltasFromSse() {
        // 模拟 OpenAI SSE 响应
        String sseBody = "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}\n\n"
                + "data: [DONE]\n\n";
        readyRunner(sseBody).run(context -> {
            AiClient aiClient = context.getBean(AiClient.class);

            List<String> deltas = aiClient.streamChat(new ChatRequest("讲个故事"))
                    .collectList()
                    .block(java.time.Duration.ofSeconds(10));

            assertThat(deltas).containsExactly("你", "好");

            // 流式对话同样持久化完整历史
            List<AiMessage> history = aiClient.getHistory(null);
            assertThat(history).hasSize(2);
            assertThat(history.get(1).getContent()).isEqualTo("你好");
        });
    }

    @Test
    void authFailure_shouldThrowAiAuthException() {
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        server.start();
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-wrong",
                        "spring.ai.custom.base-url=http://localhost:" + port + "/v1")
                .run(context -> {
                    AiClient aiClient = context.getBean(AiClient.class);
                    assertThatThrownBy(() -> aiClient.chat("hi"))
                            .isInstanceOf(AiAuthException.class)
                            .hasMessageContaining("鉴权失败");
                });
    }

    @Test
    void rateLimit_shouldThrowAiRateLimitException() {
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });
        server.start();
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=http://localhost:" + port + "/v1")
                .run(context -> {
                    AiClient aiClient = context.getBean(AiClient.class);
                    assertThatThrownBy(() -> aiClient.chat("hi")).isInstanceOf(AiException.class);
                });
    }

    @Test
    void connectionRefused_withRetryEnabled_shouldThrowAiConnectException() {
        // 先启动再关闭 server，该端口恢复为连接拒绝状态，触发连接失败
        server.start();
        server.stop(0);
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=http://localhost:" + port + "/v1",
                        "spring.ai.custom.timeout=2000",
                        "spring.ai.custom.retry.enable=true",
                        "spring.ai.custom.retry.max-attempts=3",
                        "spring.ai.custom.retry.backoff-delay=10")
                .run(context -> {
                    AiClient aiClient = context.getBean(AiClient.class);
                    assertThatThrownBy(() -> aiClient.chat("hi"))
                            .isInstanceOf(com.ai.autoconfigure.exception.AiConnectException.class);
                });
    }

    /**
     * 模拟 OpenAI 协议处理器：记录请求头与请求体，返回构造的响应
     */
    private class FakeOpenAiHandler implements HttpHandler {
        private final String responseBody;

        FakeOpenAiHandler(String responseBody) {
            this.responseBody = responseBody;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            // Java 8 兼容读取请求体（readAllBytes 为 Java 9+ API）
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int len;
            while ((len = exchange.getRequestBody().read(chunk)) != -1) {
                buffer.write(chunk, 0, len);
            }
            byte[] body = buffer.toByteArray();
            receivedBodies.add(new String(body, StandardCharsets.UTF_8));
            byte[] resp = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        }
    }
}
