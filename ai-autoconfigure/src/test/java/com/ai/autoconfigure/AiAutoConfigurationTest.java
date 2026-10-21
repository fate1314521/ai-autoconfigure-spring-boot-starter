package com.ai.autoconfigure;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.adapter.AiProviderAdapterRegistry;
import com.ai.autoconfigure.adapter.DeepSeekAdapter;
import com.ai.autoconfigure.adapter.OllamaAdapter;
import com.ai.autoconfigure.adapter.OpenAiAdapter;
import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.repository.AiHistoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自动装配单元测试
 * <p>
 * 验证配置开启/关闭、Bean 是否装配成功、多厂商适配器选择、自定义 Bean 覆盖、启动校验。
 * </p>
 *
 * @author ai-autoconfigure
 */
class AiAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AiAutoConfiguration.class));

    @Test
    void disabledByDefault_shouldNotLoadAnyBean() {
        // 未配置 enable 时（默认 false），不应装配任何 Bean
        runner.run(context -> assertThat(context).doesNotHaveBean(AiClient.class));
    }

    @Test
    void enabled_shouldLoadCoreBeans() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .run(context -> {
                    assertThat(context).hasSingleBean(AiClient.class);
                    assertThat(context).hasSingleBean(AiProviderAdapterRegistry.class);
                    assertThat(context).hasSingleBean(AiHistoryRepository.class);
                    assertThat(context.getBean(AiClient.class)).isInstanceOf(com.ai.autoconfigure.client.DefaultAiClient.class);
                });
    }

    @Test
    void providerDeepSeek_shouldSelectDeepSeekAdapter() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.provider=deepseek",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.deepseek.com")
                .run(context -> {
                    AiProviderAdapterRegistry registry = context.getBean(AiProviderAdapterRegistry.class);
                    assertThat(registry.getAdapter("deepseek")).isInstanceOf(DeepSeekAdapter.class);
                    assertThat(registry.getAdapter("deepseek").getProviderName()).isEqualTo("deepseek");
                });
    }

    @Test
    void providerOllama_shouldNotRequireApiKey() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.provider=ollama",
                        "spring.ai.custom.model-name=llama3")
                .run(context -> {
                    // ollama 无需 api-key/base-url，应正常装配
                    assertThat(context).hasSingleBean(AiClient.class);
                    AiProviderAdapterRegistry registry = context.getBean(AiProviderAdapterRegistry.class);
                    assertThat(registry.getAdapter("ollama")).isInstanceOf(OllamaAdapter.class);
                    assertThat(context.getBean(AiCustomProperties.class).getBaseUrl()).isEqualTo("http://localhost:11434");
                });
    }

    @Test
    void registry_shouldContainBuiltInProviders() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .run(context -> {
                    AiProviderAdapterRegistry registry = context.getBean(AiProviderAdapterRegistry.class);
                    assertThat(registry.getProviderNames())
                            .containsExactlyInAnyOrder("openai", "deepseek", "qwen", "ollama", "volcengine");
                    assertThat(registry.getAdapter("openai")).isInstanceOf(OpenAiAdapter.class);
                    // 不区分大小写
                    assertThat(registry.getAdapter("DeepSeek")).isInstanceOf(DeepSeekAdapter.class);
                });
    }

    @Test
    void customProviderBean_shouldRegisterAndBeSelectable() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.provider=myai",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.myai.example")
                .withUserConfiguration(CustomAdapterConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(AiClient.class);
                    AiProviderAdapterRegistry registry = context.getBean(AiProviderAdapterRegistry.class);
                    // 自定义厂商已注册，且内置厂商仍然可用
                    assertThat(registry.contains("myai")).isTrue();
                    assertThat(registry.getAdapter("myai").getProviderName()).isEqualTo("myai");
                    assertThat(registry.getProviderNames())
                            .contains("openai", "deepseek", "qwen", "ollama", "myai");
                });
    }

    @Test
    void customAdapterWithSameName_shouldOverrideBuiltIn() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.provider=openai",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .withUserConfiguration(OverrideOpenAiConfig.class)
                .run(context -> {
                    AiProviderAdapterRegistry registry = context.getBean(AiProviderAdapterRegistry.class);
                    // 同名厂商覆盖内置实现
                    assertThat(registry.getAdapter("openai")).isInstanceOf(OverrideOpenAiConfig.CustomOpenAiAdapter.class);
                });
    }

    @Test
    void missingApiKeyForOpenAi_shouldFailStartup() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .run(context -> {
                    // openai 缺少 api-key，启动校验应失败
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class);
                });
    }

    @Test
    void unsupportedProvider_shouldFailStartup() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.provider=unknown",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://example.com")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void customAiClientBean_shouldOverrideDefault() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .withUserConfiguration(CustomClientConfig.class)
                .run(context -> {
                    assertThat(context.getBean(AiClient.class))
                            .isInstanceOf(CustomClientConfig.CustomAiClient.class);
                });
    }

    @Test
    void customHistoryRepository_shouldOverrideDefault() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .withUserConfiguration(CustomRepositoryConfig.class)
                .run(context -> {
                    assertThat(context.getBean(AiHistoryRepository.class))
                            .isInstanceOf(CustomRepositoryConfig.CustomRepository.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomClientConfig {
        @Bean
        AiClient customAiClient() {
            return new CustomAiClient();
        }

        static class CustomAiClient implements AiClient {
            @Override
            public String chat(String prompt) {
                return "custom";
            }

            @Override
            public com.ai.autoconfigure.model.ChatResponse chat(com.ai.autoconfigure.model.ChatRequest request) {
                return new com.ai.autoconfigure.model.ChatResponse("custom");
            }

            @Override
            public reactor.core.publisher.Flux<String> streamChat(com.ai.autoconfigure.model.ChatRequest request) {
                return reactor.core.publisher.Flux.empty();
            }

            @Override
            public String chatWithTemplate(String templateName, java.util.Map<String, Object> params) {
                return "custom";
            }

            @Override
            public String chatWithTemplate(String sessionId, String templateName, java.util.Map<String, Object> params) {
                return "custom";
            }

            @Override
            public reactor.core.publisher.Flux<String> streamChatWithTemplate(String templateName, java.util.Map<String, Object> params) {
                return reactor.core.publisher.Flux.empty();
            }

            @Override
            public float[] embed(String text) {
                return new float[0];
            }

            @Override
            public java.util.List<float[]> embed(java.util.List<String> texts) {
                return java.util.Collections.emptyList();
            }

            @Override
            public java.util.List<com.ai.autoconfigure.model.AiMessage> getHistory(String sessionId) {
                return java.util.Collections.emptyList();
            }

            @Override
            public void clearHistory(String sessionId) {
            }

            @Override
            public void clearAllHistory() {
            }

            @Override
            public String chatWithTemplateAB(String templateName, java.util.Map<String, Object> params) {
                return "custom";
            }

            @Override
            public String chatWithTemplateVersion(String templateName, String version, java.util.Map<String, Object> params) {
                return "custom";
            }

            @Override
            public reactor.core.publisher.Flux<com.ai.autoconfigure.model.StreamEvent> streamChatEvents(com.ai.autoconfigure.model.ChatRequest request) {
                return reactor.core.publisher.Flux.empty();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomRepositoryConfig {
        @Bean
        AiHistoryRepository customRepository() {
            return new CustomRepository();
        }

        static class CustomRepository implements AiHistoryRepository {
            @Override
            public java.util.List<com.ai.autoconfigure.model.AiMessage> getHistory(String sessionId) {
                return java.util.Collections.emptyList();
            }

            @Override
            public void append(String sessionId, com.ai.autoconfigure.model.AiMessage message) {
            }

            @Override
            public void clear(String sessionId) {
            }
        }
    }

    /** 自定义厂商适配器（模拟业务方扩展，如 Moonshot / GLM 等自建协议） */
    @Configuration(proxyBeanMethods = false)
    static class CustomAdapterConfig {
        @Bean
        AiProviderAdapter myAiAdapter() {
            return new MyAiAdapter();
        }

        static class MyAiAdapter implements AiProviderAdapter {
            @Override
            public String getProviderName() {
                return "myai";
            }

            @Override
            public String buildEndpoint(AiCustomProperties props) {
                return props.getBaseUrl() + "/v1/chat";
            }

            @Override
            public java.util.Map<String, String> buildHeaders(AiCustomProperties props) {
                java.util.Map<String, String> headers = new java.util.HashMap<>();
                headers.put("Content-Type", "application/json");
                headers.put("X-API-Key", props.getApiKey());
                return headers;
            }

            @Override
            public java.util.Map<String, Object> buildRequestBody(ChatRequest request, AiCustomProperties props) {
                java.util.Map<String, Object> body = new java.util.HashMap<>();
                body.put("model", props.getModelName());
                body.put("query", request.getPrompt());
                return body;
            }

            @Override
            public ChatResponse parseResponse(String responseBody) {
                return new ChatResponse(responseBody);
            }

            @Override
            public void parseStreamLine(String line, java.util.function.Consumer<String> tokenConsumer) {
                tokenConsumer.accept(line);
            }
        }
    }

    /** 与内置 openai 同名的自定义适配器，验证覆盖语义 */
    @Configuration(proxyBeanMethods = false)
    static class OverrideOpenAiConfig {
        @Bean
        AiProviderAdapter customOpenAiAdapter() {
            return new CustomOpenAiAdapter();
        }

        static class CustomOpenAiAdapter extends OpenAiAdapter {
            @Override
            public String buildEndpoint(AiCustomProperties props) {
                return props.getBaseUrl() + "/custom/chat";
            }
        }
    }
}
