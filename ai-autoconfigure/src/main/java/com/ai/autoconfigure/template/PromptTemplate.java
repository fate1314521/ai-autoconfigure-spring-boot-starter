package com.ai.autoconfigure.template;

import java.util.Map;

/**
 * Prompt 模板模型
 * <p>
 * 支持模板版本化与 AB 实验：
 * <ul>
 *     <li>name：模板名称，同一名称下可注册多个 version</li>
 *     <li>version：版本号，如 "v1"、"v2"，用于灰度发布与回滚</li>
 *     <li>content：模板文本，占位符格式 {paramName}</li>
 *     <li>weight：AB 实验权重，>0 时参与加权随机路由，0 表示不参与 AB（按版本精确匹配）</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class PromptTemplate {

    /** 模板名称 */
    private final String name;

    /** 版本号 */
    private final String version;

    /** 模板文本 */
    private final String content;

    /** AB 实验权重（>=0，0 表示不参与加权随机） */
    private final double weight;

    public PromptTemplate(String name, String version, String content, double weight) {
        this.name = name;
        this.version = version;
        this.content = content;
        this.weight = weight;
    }

    /**
     * 快捷构造：默认版本 "default"，权重 1.0
     *
     * @param name    模板名称
     * @param content 模板文本
     */
    public PromptTemplate(String name, String content) {
        this(name, "default", content, 1.0);
    }

    /**
     * 渲染模板：将 {paramName} 占位符替换为参数值
     *
     * @param params 参数键值对
     * @return 渲染后的文本
     */
    public String render(Map<String, Object> params) {
        return AiPromptTemplate.render(content, params);
    }

    public String getName() {
        return name;
    }

    public String getVersion() {
        return version;
    }

    public String getContent() {
        return content;
    }

    public double getWeight() {
        return weight;
    }

    @Override
    public String toString() {
        return "PromptTemplate{name='" + name + "', version='" + version + "', weight=" + weight + "}";
    }
}
