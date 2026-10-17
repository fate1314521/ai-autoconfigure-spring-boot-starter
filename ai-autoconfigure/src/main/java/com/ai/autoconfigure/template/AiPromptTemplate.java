package com.ai.autoconfigure.template;

import java.util.Map;

/**
 * Prompt 消息模板渲染工具
 * <p>
 * 支持 yml 预设模板中的 {paramName} 占位符替换。
 * 使用精确字符串替换（非正则），模板中的 JSON 大括号等特殊内容不受影响；
 * 未匹配到参数的占位符将原样保留。
 * </p>
 *
 * @author ai-autoconfigure
 */
public final class AiPromptTemplate {

    private AiPromptTemplate() {
        // 工具类禁止实例化
    }

    /**
     * 渲染模板：将 {paramName} 占位符替换为参数值
     *
     * @param template 模板文本
     * @param params   参数键值对（值为 null 时替换为空串）
     * @return 渲染后的文本
     */
    public static String render(String template, Map<String, Object> params) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        if (params == null || params.isEmpty()) {
            return template;
        }
        String result = template;
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String placeholder = "{" + entry.getKey() + "}";
            if (result.contains(placeholder)) {
                String value = entry.getValue() != null ? String.valueOf(entry.getValue()) : "";
                result = result.replace(placeholder, value);
            }
        }
        return result;
    }
}
