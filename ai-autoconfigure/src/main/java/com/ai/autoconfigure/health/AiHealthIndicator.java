package com.ai.autoconfigure.health;

import com.ai.autoconfigure.adapter.AiProviderAdapter;
import com.ai.autoconfigure.properties.AiCustomProperties;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.Map;

/**
 * AI 服务健康检查指示器
 * <p>
 * 集成 Spring Boot Actuator，在 /actuator/health 端点暴露 AI 服务连通性状态。
 * 仅当项目中引入了 spring-boot-starter-actuator 时生效。
 * </p>
 * <p>
 * 探测逻辑（真实 HTTP 请求，非静态信息）：
 * <ul>
 *     <li>探测路径由适配器提供（Ollama {@code /api/tags}，OpenAI 兼容 {@code /models}）；</li>
 *     <li>HTTP 200 → UP（携带 provider / baseUrl / model 详情）；</li>
 *     <li>其他状态码 → DOWN（携带 status，如 api-key 失效返回 401）；</li>
 *     <li>连接失败/超时 → DOWN（携带 error）；</li>
 *     <li>探测使用独立的短超时（默认 5 秒），避免 AI 服务挂起时阻塞整个 /actuator/health；</li>
 *     <li>任何异常都不向外抛出（Actuator 约定：health() 返回 DOWN 而非抛异常）。</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(AiHealthIndicator.class);

    /** 健康探测独立超时（毫秒）：必须远小于业务超时，防止拖垮 /actuator/health */
    private static final long HEALTH_CHECK_TIMEOUT_MILLIS = 5000;

    private final AiProviderAdapter adapter;
    private final AiCustomProperties properties;
    private final CloseableHttpClient httpClient;

    public AiHealthIndicator(AiProviderAdapter adapter, AiCustomProperties properties, CloseableHttpClient httpClient) {
        this.adapter = adapter;
        this.properties = properties;
        this.httpClient = httpClient;
    }

    @Override
    public Health health() {
        try {
            // 使用 Ollama 的 /api/tags 或 OpenAI 兼容的 /models 端点做轻量探测
            String checkUrl = buildHealthCheckUrl();
            HttpGet httpGet = new HttpGet(checkUrl);
            Map<String, String> headers = adapter.buildHeaders(properties);
            headers.forEach(httpGet::setHeader);
            // 探测级短超时（连接/响应/连接池排队均 5 秒，覆盖全局配置）：
            // AI 服务挂起或连接池耗尽时 5 秒内返回 DOWN 而不是长时间阻塞 /actuator/health
            httpGet.setConfig(RequestConfig.custom()
                    .setConnectTimeout(Timeout.ofMilliseconds(HEALTH_CHECK_TIMEOUT_MILLIS))
                    .setResponseTimeout(Timeout.ofMilliseconds(HEALTH_CHECK_TIMEOUT_MILLIS))
                    .setConnectionRequestTimeout(Timeout.ofMilliseconds(HEALTH_CHECK_TIMEOUT_MILLIS))
                    .build());

            try (CloseableHttpResponse response = httpClient.execute(httpGet)) {
                int code = response.getCode();
                if (code == 200) {
                    return Health.up()
                            .withDetail("provider", adapter.getProviderName())
                            .withDetail("baseUrl", properties.getBaseUrl())
                            .withDetail("model", properties.getModelName())
                            .build();
                } else {
                    return Health.down()
                            .withDetail("provider", adapter.getProviderName())
                            .withDetail("status", code)
                            .withDetail("baseUrl", properties.getBaseUrl())
                            .build();
                }
            }
        } catch (Exception e) {
            log.debug("AI health check failed", e);
            return Health.down()
                    .withDetail("provider", adapter.getProviderName())
                    .withDetail("error", e.getMessage())
                    .build();
        }
    }

    private String buildHealthCheckUrl() {
        String base = properties.getBaseUrl();
        if (base == null || base.isEmpty()) {
            base = "http://localhost:11434";
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        // 探测路径由适配器提供（Ollama 为 /api/tags，OpenAI 兼容为 /models），消除硬编码分支
        return base + adapter.getHealthCheckPath();
    }
}
