package com.ai.autoconfigure.rag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 递归字符切分器（默认实现）
 * <p>
 * 参考 LangChain / LangChain4j 的 RecursiveCharacterTextSplitter 思路：
 * 每个块尽量不超过 chunkSize，切分时按分隔符优先级（段落 → 换行 → 标点 → 空格）
 * 从块末尾向前寻找最近的断点，避免把句子切断；当优先级较高的分隔符在窗口内不存在时，
 * 自动降级到下一优先级，全部未命中才按 chunkSize 硬切。
 * 相邻块保留 chunkOverlap 个字符的重叠，保证跨块语义连续。
 * </p>
 * <p>线程安全：无可变状态，可复用。</p>
 *
 * @author ai-autoconfigure
 */
public class RecursiveCharacterTextSplitter implements DocumentSplitter {

    /** 默认断点优先级 */
    public static final List<String> DEFAULT_SEPARATORS = Arrays.asList(
            "\n\n", "\n", "。", "！", "？", "；", "，", ". ", "! ", "? ", "; ", ", ", " ");

    private final int chunkSize;
    private final int chunkOverlap;
    private final List<String> separators;

    /**
     * @param chunkSize    单块最大字符数
     * @param chunkOverlap 相邻块重叠字符数
     * @param separators   断点优先级列表（为空时使用默认值）
     */
    public RecursiveCharacterTextSplitter(int chunkSize, int chunkOverlap, List<String> separators) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize 必须大于 0，当前值: " + chunkSize);
        }
        this.chunkSize = chunkSize;
        // 防御性收敛：重叠不得超过块大小，否则无法推进切分游标
        int maxOverlap = chunkSize - 1;
        this.chunkOverlap = Math.max(0, Math.min(chunkOverlap, maxOverlap));
        this.separators = (separators == null || separators.isEmpty())
                ? new ArrayList<>(DEFAULT_SEPARATORS)
                : new ArrayList<>(separators);
    }

    @Override
    public List<String> split(String text) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) {
            return chunks;
        }
        // 统一换行符，避免 \r\n 影响断点匹配与重叠计算
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        int length = normalized.length();
        int start = 0;
        while (start < length) {
            int hardEnd = Math.min(start + chunkSize, length);
            int end = hardEnd;
            if (hardEnd < length) {
                int breakPoint = findBreakPoint(normalized, start, hardEnd);
                if (breakPoint > start && breakPoint <= hardEnd) {
                    end = breakPoint;
                }
            }
            String chunk = normalized.substring(start, end).trim();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end >= length) {
                break;
            }
            // 下一个块起点回退 overlap 个字符；必须保证前进，防止死循环
            int nextStart = end - chunkOverlap;
            start = nextStart > start ? nextStart : end;
        }
        return chunks;
    }

    /**
     * 在 [start, hardEnd) 窗口内按分隔符优先级寻找最佳断点。
     * <p>为避免产生过短的块，断点须位于窗口后半段（&gt;= chunkSize/2）。
     * 命中分隔符时把分隔符保留在上一块末尾。</p>
     *
     * @return 断点位置（作为上一块的结束下标）；未找到返回 hardEnd
     */
    private int findBreakPoint(String text, int start, int hardEnd) {
        int minBreak = start + Math.max(1, chunkSize / 2);
        for (String separator : separators) {
            if (separator == null || separator.isEmpty()) {
                continue;
            }
            int fromIndex = hardEnd - separator.length();
            if (fromIndex < 0) {
                continue;
            }
            int index = text.lastIndexOf(separator, fromIndex);
            if (index >= minBreak && index + separator.length() <= hardEnd) {
                return index + separator.length();
            }
        }
        return hardEnd;
    }
}
