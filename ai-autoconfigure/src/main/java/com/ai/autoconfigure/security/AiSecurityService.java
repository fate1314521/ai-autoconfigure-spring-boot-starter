package com.ai.autoconfigure.security;

import com.ai.autoconfigure.properties.AiSecurityProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI 安全服务
 * <p>
 * 提供两类安全能力：
 * <ol>
 *     <li>PII 脱敏：对文本中的手机号、邮箱、身份证号、银行卡号进行掩码替换，
 *         防止敏感信息通过日志或模型响应泄漏。</li>
 *     <li>越狱/提示注入检测：基于关键词匹配识别疑似越狱的请求，
 *         命中后可配置为拦截（抛出异常）或仅记录审计日志。</li>
 * </ol>
 * 所有能力均可通过 {@link AiSecurityProperties} 配置开关控制，默认关闭脱敏与拦截，
 * 仅保留审计日志。
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiSecurityService {

    private static final Logger log = LoggerFactory.getLogger(AiSecurityService.class);

    private final AiSecurityProperties properties;

    // ==================== PII 正则模式 ====================

    /** 中国大陆手机号：1 开头，第二位 3-9，共 11 位 */
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");

    /** 邮箱地址 */
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");

    /** 中国大陆身份证号：18 位（最后一位可为 X） */
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)\\d{17}[\\dXx](?!\\d)");

    /** 银行卡号：16-19 位连续数字 */
    private static final Pattern BANK_CARD_PATTERN = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");

    public AiSecurityService(AiSecurityProperties properties) {
        this.properties = properties != null ? properties : new AiSecurityProperties();
    }

    /**
     * 对文本中的 PII 进行脱敏
     * <p>
     * 脱敏规则：
     * <ul>
     *     <li>手机号：保留前 3 后 4，中间替换为 ****（如 138****1234）</li>
     *     <li>邮箱：保留首字符和 @ 后域名，中间替换为 ***（如 a***@example.com）</li>
     *     <li>身份证：保留前 4 后 4，中间替换为 **********</li>
     *     <li>银行卡：保留前 4 后 4，中间替换为 ****</li>
     * </ul>
     * 若未开启 mask-pii，原样返回。
     * </p>
     *
     * @param text 原始文本
     * @return 脱敏后的文本
     */
    public String maskPii(String text) {
        if (!properties.isMaskPii() || text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        // 注意顺序：先处理长数字（银行卡、身份证），再处理手机号，避免短模式误匹配
        result = replaceByMatcher(BANK_CARD_PATTERN, result, new MaskFunction() {
            @Override
            public String apply(String matched) {
                return matched.substring(0, 4) + "****" + matched.substring(matched.length() - 4);
            }
        });
        result = replaceByMatcher(ID_CARD_PATTERN, result, new MaskFunction() {
            @Override
            public String apply(String matched) {
                return matched.substring(0, 4) + "**********" + matched.substring(matched.length() - 4);
            }
        });
        result = replaceByMatcher(PHONE_PATTERN, result, new MaskFunction() {
            @Override
            public String apply(String matched) {
                return matched.substring(0, 3) + "****" + matched.substring(7);
            }
        });
        result = replaceByMatcher(EMAIL_PATTERN, result, new MaskFunction() {
            @Override
            public String apply(String matched) {
                int atIndex = matched.indexOf('@');
                String prefix = matched.substring(0, atIndex);
                String domain = matched.substring(atIndex);
                if (prefix.length() <= 1) {
                    return prefix + "***" + domain;
                }
                return prefix.charAt(0) + "***" + domain;
            }
        });
        return result;
    }

    /**
     * 匹配处理函数接口（Java 8 兼容，避免使用 Java 9+ 的 Matcher.replaceAll(Function)）
     */
    private interface MaskFunction {
        String apply(String matched);
    }

    /**
     * 使用 Pattern + Matcher 循环替换（Java 8 兼容实现）
     *
     * @param pattern  正则模式
     * @param input    输入文本
     * @param func     匹配处理函数
     * @return 替换后的文本
     */
    private String replaceByMatcher(Pattern pattern, String input, MaskFunction func) {
        Matcher matcher = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement(func.apply(matcher.group())));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 检测文本是否包含越狱/提示注入关键词
     *
     * @param text 待检测文本
     * @return true 表示命中越狱关键词
     */
    public boolean containsJailbreak(String text) {
        if (!properties.isBlockJailbreak() || text == null || text.isEmpty()) {
            return false;
        }
        List<String> keywords = properties.getJailbreakKeywords();
        if (keywords == null || keywords.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase();
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isEmpty() && lower.contains(keyword.toLowerCase())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 执行安全检查：PII 脱敏 + 越狱检测
     * <p>
     * 若开启越狱拦截且命中关键词，记录审计日志后抛出 {@link AiSecurityException}；
     * 若仅开启脱敏，返回脱敏后的文本。
     * </p>
     *
     * @param text 原始文本
     * @return 脱敏后的文本
     * @throws AiSecurityException 越狱拦截命中时抛出
     */
    public String sanitize(String text) {
        if (text == null) {
            return null;
        }
        if (containsJailbreak(text)) {
            if (properties.isAuditLog()) {
                log.warn("[AI-SECURITY] 检测到疑似越狱/提示注入请求，已拦截。原文摘要: {}",
                        truncate(maskPii(text), 200));
            }
            throw new AiSecurityException("请求包含疑似越狱或提示注入内容，已被安全策略拦截");
        }
        return maskPii(text);
    }

    /**
     * 记录安全审计日志
     *
     * @param sessionId 会话ID
     * @param action    操作类型
     * @param detail    详情（已脱敏）
     */
    public void audit(String sessionId, String action, String detail) {
        if (properties.isAuditLog()) {
            log.info("[AI-AUDIT] sessionId={}, action={}, detail={}", sessionId, action, truncate(detail, 500));
        }
    }

    /**
     * 截断文本至指定长度
     */
    private String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() > maxLen ? text.substring(0, maxLen) + "...(截断)" : text;
    }

    public AiSecurityProperties getProperties() {
        return properties;
    }
}
