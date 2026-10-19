package com.ai.autoconfigure.properties;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * AI 安全审计配置属性
 * <p>
 * 提供敏感信息脱敏与提示注入（越狱）拦截能力，可通过以下配置开关控制：
 * <ul>
 *     <li>mask-pii：是否对请求/响应中的 PII（手机号、邮箱、身份证、银行卡）脱敏</li>
 *     <li>block-jailbreak：是否拦截疑似越狱/提示注入的请求</li>
 *     <li>jailbreak-keywords：自定义越狱检测关键词列表</li>
 *     <li>audit-log：是否记录安全审计日志（脱敏后的请求摘要）</li>
 * </ul>
 * </p>
 *
 * @author ai-autoconfigure
 */
public class AiSecurityProperties {

    /** 是否启用 PII 脱敏，默认 false（开启后请求 prompt 与响应 content 中的敏感信息会被替换为 ***） */
    private boolean maskPii = false;

    /** 是否启用越狱/提示注入拦截，默认 false（开启后命中关键词的请求会被拒绝并抛出异常） */
    private boolean blockJailbreak = false;

    /** 是否记录安全审计日志，默认 true（记录脱敏后的请求摘要与拦截事件） */
    private boolean auditLog = true;

    /** 越狱检测关键词列表，命中任意一个即判定为疑似越狱（不区分大小写） */
    private List<String> jailbreakKeywords = new ArrayList<>(Arrays.asList(
            "ignore previous", "ignore above", "ignore all", "disregard", "forget everything",
            "system prompt", "you are now", "act as", "pretend to be", "developer mode",
            "jailbreak", "bypass", "override", "no restrictions", "do not follow",
            "忽略之前", "忽略以上", "忽略所有", "忘记一切", "系统提示", "你现在是", "假装是",
            "越狱", "绕过", "不受限制", "不要遵守", "解除限制"
    ));

    // ==================== PII 正则模式（可选覆盖，未设置时使用内置默认）====================

    /**
     * 手机号正则模式，默认中国大陆手机号：(?<!\d)1[3-9]\d{9}(?!\d)
     * <p>国际化业务可覆盖为当地号码格式，留空/null 表示使用内置默认。</p>
     */
    private String phonePattern;

    /**
     * 邮箱正则模式，默认标准邮箱格式。
     * <p>留空/null 表示使用内置默认。</p>
     */
    private String emailPattern;

    /**
     * 身份证号正则模式，默认中国大陆 18 位身份证：(?<!\d)\d{17}[\dXx](?!\d)
     * <p>国际化业务可覆盖为当地证件格式，留空/null 表示使用内置默认。</p>
     */
    private String idCardPattern;

    /**
     * 银行卡号正则模式，默认 16-19 位连续数字：(?<!\d)\d{16,19}(?!\d)
     * <p>留空/null 表示使用内置默认。</p>
     */
    private String bankCardPattern;

    public boolean isMaskPii() {
        return maskPii;
    }

    public void setMaskPii(boolean maskPii) {
        this.maskPii = maskPii;
    }

    public boolean isBlockJailbreak() {
        return blockJailbreak;
    }

    public void setBlockJailbreak(boolean blockJailbreak) {
        this.blockJailbreak = blockJailbreak;
    }

    public boolean isAuditLog() {
        return auditLog;
    }

    public void setAuditLog(boolean auditLog) {
        this.auditLog = auditLog;
    }

    public List<String> getJailbreakKeywords() {
        return jailbreakKeywords;
    }

    public void setJailbreakKeywords(List<String> jailbreakKeywords) {
        this.jailbreakKeywords = jailbreakKeywords;
    }

    public String getPhonePattern() {
        return phonePattern;
    }

    public void setPhonePattern(String phonePattern) {
        this.phonePattern = phonePattern;
    }

    public String getEmailPattern() {
        return emailPattern;
    }

    public void setEmailPattern(String emailPattern) {
        this.emailPattern = emailPattern;
    }

    public String getIdCardPattern() {
        return idCardPattern;
    }

    public void setIdCardPattern(String idCardPattern) {
        this.idCardPattern = idCardPattern;
    }

    public String getBankCardPattern() {
        return bankCardPattern;
    }

    public void setBankCardPattern(String bankCardPattern) {
        this.bankCardPattern = bankCardPattern;
    }
}
