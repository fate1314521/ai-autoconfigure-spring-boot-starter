package com.ai.autoconfigure.rag;

import java.util.List;

/**
 * 文档切分扩展点
 * <p>
 * 负责将长文本切分为适合向量化与检索的片段。默认实现
 * {@link RecursiveCharacterTextSplitter} 按分隔符优先级寻找断点，
 * 业务方可实现此接口注册 Bean 覆盖默认切分策略（如按 Markdown 标题、代码块、表格切分）。
 * </p>
 *
 * @author ai-autoconfigure
 */
public interface DocumentSplitter {

    /**
     * 切分文本
     *
     * @param text 原始文本
     * @return 切分后的片段列表（已去除首尾空白，不含空片段）
     */
    List<String> split(String text);
}
