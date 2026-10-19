package com.ai.autoconfigure.template;

import com.ai.autoconfigure.exception.AiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.ai.autoconfigure.template.PromptTemplate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Prompt 模板注册表
 * <p>
 * 提供模板版本化管理与 AB 实验加权路由能力：
 * <ul>
 *     <li>register：注册模板（同名不同 version 自动归组）</li>
 *     <li>getTemplate(name)：获取默认版本（version=default）</li>
 *     <li>getTemplate(name, version)：获取指定版本</li>
 *     <li>getTemplateForAB(name)：按权重随机选择一个版本（AB 实验路由）</li>
 *     <li>render(name, params)：使用默认版本渲染</li>
 *     <li>renderAB(name, params)：使用 AB 路由选中的版本渲染</li>
 * </ul>
 * 业务方可通过声明 {@link PromptTemplate} Bean 或调用 register 方法注册模板；
 * 配置文件中的 {@code spring.ai.custom.templates} 也会自动注册为默认版本。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiPromptTemplateRegistry {

    private static final Logger log = LoggerFactory.getLogger(AiPromptTemplateRegistry.class);

    /** 模板名 -> 版本号 -> 模板 */
    private final Map<String, Map<String, PromptTemplate>> templates = new LinkedHashMap<>();

    /**
     * 注册一个模板版本
     *
     * @param template 模板
     */
    public void register(PromptTemplate template) {
        if (template == null || template.getName() == null || template.getName().isEmpty()) {
            throw new IllegalArgumentException("模板名称不能为空");
        }
        templates.computeIfAbsent(template.getName(), k -> new LinkedHashMap<>())
                .put(template.getVersion() != null ? template.getVersion() : "default", template);
        log.info("[AI] 模板已注册: name={}, version={}, weight={}",
                template.getName(), template.getVersion(), template.getWeight());
    }

    /**
     * 批量注册模板
     *
     * @param templateList 模板列表
     */
    public void registerAll(List<PromptTemplate> templateList) {
        if (templateList != null) {
            for (PromptTemplate t : templateList) {
                register(t);
            }
        }
    }

    /**
     * 从 yml 配置的简单模板表批量注册（name -> content，默认版本、权重 1.0）
     *
     * @param simpleTemplates 简单模板表
     */
    public void registerFromSimpleMap(Map<String, String> simpleTemplates) {
        if (simpleTemplates == null || simpleTemplates.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : simpleTemplates.entrySet()) {
            register(new PromptTemplate(entry.getKey(), entry.getValue()));
        }
    }

    /**
     * 获取指定名称的默认版本模板
     *
     * @param name 模板名称
     * @return 模板
     * @throws AiException 模板不存在时抛出
     */
    public PromptTemplate getTemplate(String name) {
        return getTemplate(name, "default");
    }

    /**
     * 获取指定名称和版本的模板
     *
     * @param name    模板名称
     * @param version 版本号
     * @return 模板
     * @throws AiException 模板或版本不存在时抛出
     */
    public PromptTemplate getTemplate(String name, String version) {
        Map<String, PromptTemplate> versions = templates.get(name);
        if (versions == null || versions.isEmpty()) {
            throw new AiException("AI_TEMPLATE_NOT_FOUND",
                    "未找到消息模板: " + name + "，请在 spring.ai.custom.templates 中配置或注册 PromptTemplate Bean");
        }
        PromptTemplate template = versions.get(version != null ? version : "default");
        if (template == null) {
            throw new AiException("AI_TEMPLATE_VERSION_NOT_FOUND",
                    "模板 " + name + " 不存在版本: " + version + "，可用版本: " + versions.keySet());
        }
        return template;
    }

    /**
     * AB 实验路由：按权重随机选择一个版本
     * <p>
     * 若该模板只有一个版本，直接返回；
     * 若所有版本权重均为 0，则返回默认版本；
     * 否则按权重加权随机选择。
     * </p>
     *
     * @param name 模板名称
     * @return 选中的模板
     */
    public PromptTemplate getTemplateForAB(String name) {
        Map<String, PromptTemplate> versions = templates.get(name);
        if (versions == null || versions.isEmpty()) {
            throw new AiException("AI_TEMPLATE_NOT_FOUND",
                    "未找到消息模板: " + name + "，请在 spring.ai.custom.templates 中配置或注册 PromptTemplate Bean");
        }
        List<PromptTemplate> versionList = new ArrayList<>(versions.values());
        if (versionList.size() == 1) {
            return versionList.get(0);
        }
        // 计算总权重
        double totalWeight = 0;
        for (PromptTemplate t : versionList) {
            if (t.getWeight() > 0) {
                totalWeight += t.getWeight();
            }
        }
        if (totalWeight <= 0) {
            // 所有权重为 0，返回默认版本
            return getTemplate(name, "default");
        }
        // 加权随机选择
        double random = ThreadLocalRandom.current().nextDouble(totalWeight);
        double cumulative = 0;
        for (PromptTemplate t : versionList) {
            if (t.getWeight() <= 0) {
                continue;
            }
            cumulative += t.getWeight();
            if (random < cumulative) {
                return t;
            }
        }
        return versionList.get(versionList.size() - 1);
    }

    /**
     * 使用默认版本渲染模板
     *
     * @param name   模板名称
     * @param params 占位符参数
     * @return 渲染后的文本
     */
    public String render(String name, Map<String, Object> params) {
        return getTemplate(name).render(params);
    }

    /**
     * 使用 AB 路由选中的版本渲染模板
     *
     * @param name   模板名称
     * @param params 占位符参数
     * @return 渲染后的文本
     */
    public String renderAB(String name, Map<String, Object> params) {
        return getTemplateForAB(name).render(params);
    }

    /**
     * 获取指定模板的全部版本
     *
     * @param name 模板名称
     * @return 版本映射，模板不存在时返回空 Map
     */
    public Map<String, PromptTemplate> getVersions(String name) {
        Map<String, PromptTemplate> versions = templates.get(name);
        return versions != null ? Collections.unmodifiableMap(versions) : Collections.emptyMap();
    }

    /**
     * 判断模板是否存在
     *
     * @param name 模板名称
     * @return true 表示存在
     */
    public boolean contains(String name) {
        return templates.containsKey(name) && !templates.get(name).isEmpty();
    }

    /**
     * 获取已注册的模板名称集合
     *
     * @return 模板名称集合
     */
    public java.util.Set<String> getTemplateNames() {
        return Collections.unmodifiableSet(templates.keySet());
    }
}
