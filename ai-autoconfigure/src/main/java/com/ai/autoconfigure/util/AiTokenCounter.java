package com.ai.autoconfigure.util;

import com.ai.autoconfigure.model.AiMessage;

import java.util.List;

/**
 * Token 数量估算工具
 * <p>
 * 由于不同厂商的 tokenizer 实现不同，无法做到精确计数，
 * 这里采用启发式估算，用于上下文裁剪的预算控制：
 * <ul>
 *     <li>中文 / 日文 / 韩文字符：约 1 字符 = 1 token</li>
 *     <li>英文 / 数字 / 标点：约 4 字符 = 1 token</li>
 *     <li>混合文本分别统计后求和</li>
 * </ul>
 * 估算结果略偏保守（偏多），确保裁剪后不超出模型上下文窗口。
 * </p>
 *
 * @author ai-autoconfigure
 */
public final class AiTokenCounter {

    private AiTokenCounter() {
        // 工具类禁止实例化
    }

    /**
     * 估算单条文本的 token 数量
     *
     * @param text 待估算文本
     * @return 估算 token 数（>= 0）
     */
    public static int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjkCount = 0;
        int otherCount = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isCjk(c)) {
                cjkCount++;
            } else {
                otherCount++;
            }
        }
        // CJK 约 1 字符/token，其余约 4 字符/token，向上取整偏保守
        return cjkCount + (otherCount + 3) / 4;
    }

    /**
     * 估算单条消息的 token 数量（角色 + 内容）
     *
     * @param message 消息
     * @return 估算 token 数
     */
    public static int estimate(AiMessage message) {
        if (message == null) {
            return 0;
        }
        // 角色名 + 内容，加上消息分隔开销（每条消息约 4 token 固定开销）
        int roleTokens = message.getRole() != null ? estimate(message.getRole()) : 0;
        int contentTokens = message.getContent() != null ? estimate(message.getContent()) : 0;
        return roleTokens + contentTokens + 4;
    }

    /**
     * 估算消息列表的总 token 数量
     *
     * @param messages 消息列表
     * @return 总 token 数
     */
    public static int estimate(List<AiMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (AiMessage message : messages) {
            total += estimate(message);
        }
        // 整体对话的系统开销（每轮对话约 2 token）
        return total + 2;
    }

    /**
     * 判断字符是否为 CJK（中日韩）字符
     *
     * @param c 字符
     * @return true 表示 CJK 字符
     */
    private static boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.HANGUL_SYLLABLES
                || block == Character.UnicodeBlock.HANGUL_JAMO
                || block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO;
    }
}
