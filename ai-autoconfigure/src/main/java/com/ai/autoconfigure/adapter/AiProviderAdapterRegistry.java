package com.ai.autoconfigure.adapter;

import com.ai.autoconfigure.exception.AiException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 厂商适配器注册表
 * <p>
 * 厂商扩展的核心机制：注册表内预置内置厂商（openai / deepseek / qwen / ollama），
 * 业务方只需将自定义 {@link AiProviderAdapter} 声明为 Spring Bean，
 * 自动配置会将所有适配器 Bean 汇聚到注册表（同名时覆盖内置实现），
 * 然后在 yml 中配置 {@code spring.ai.custom.provider=<自定义厂商名>} 即可使用。
 * </p>
 * <p>
 * 示例：
 * <pre>{@code
 * @Component
 * public class MoonshotAdapter implements AiProviderAdapter {
 *     public String getProviderName() { return "moonshot"; }
 *     // ... 实现协议构建与响应解析
 * }
 * }</pre>
 * {@code spring.ai.custom.provider: moonshot}
 * </p>
 * <p>多实例场景同样生效：每个实例可配置不同的 provider（含自定义厂商）。</p>
 *
 * @author ai-autoconfigure
 */
public class AiProviderAdapterRegistry {

    /** 注册的适配器：规范化厂商名 -> 适配器（线程安全，支持运行期动态注册） */
    private final Map<String, AiProviderAdapter> adapters = new ConcurrentHashMap<>();

    /**
     * 注册厂商适配器（同名厂商覆盖已有实现）
     *
     * @param adapter 适配器实现
     * @return this（支持链式调用）
     * @throws AiException 适配器为空或 providerName 为空时抛出
     */
    public AiProviderAdapterRegistry register(AiProviderAdapter adapter) {
        if (adapter == null || adapter.getProviderName() == null || adapter.getProviderName().trim().isEmpty()) {
            throw new AiException("AI_ADAPTER_INVALID", "厂商适配器不能为空，且必须返回有效的 providerName");
        }
        adapters.put(normalize(adapter.getProviderName()), adapter);
        return this;
    }

    /**
     * 按厂商名获取适配器
     *
     * @param provider 厂商标识（不区分大小写，null/空默认 openai）
     * @return 对应适配器
     * @throws AiException 未注册该厂商时抛出（附带当前可用厂商列表）
     */
    public AiProviderAdapter getAdapter(String provider) {
        String key = normalize(provider);
        AiProviderAdapter adapter = adapters.get(key);
        if (adapter == null) {
            throw new AiException("AI_PROVIDER_UNSUPPORTED",
                    "不支持的 provider: " + provider + "，当前可用: " + getProviderNames()
                            + "；自定义厂商请注册 AiProviderAdapter Bean 后再配置 provider");
        }
        return adapter;
    }

    /**
     * 判断是否已注册某厂商
     *
     * @param provider 厂商标识（不区分大小写）
     * @return true 表示已注册
     */
    public boolean contains(String provider) {
        return adapters.containsKey(normalize(provider));
    }

    /**
     * 获取全部已注册厂商名（排序后返回，用于异常提示与自省）
     *
     * @return 厂商名集合
     */
    public Set<String> getProviderNames() {
        List<String> names = new ArrayList<>(adapters.keySet());
        Collections.sort(names);
        return new LinkedHashSet<>(names);
    }

    /**
     * 获取全部已注册适配器
     *
     * @return 适配器集合（只读）
     */
    public Collection<AiProviderAdapter> getAllAdapters() {
        return Collections.unmodifiableCollection(adapters.values());
    }

    /**
     * 厂商名规范化：转小写、去首尾空白；空值回退 openai（与工厂默认行为一致）
     */
    private String normalize(String provider) {
        return (provider == null || provider.trim().isEmpty()) ? "openai" : provider.toLowerCase().trim();
    }
}
