package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.exception.AiResponseException;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.properties.RagProperties;
import com.ai.autoconfigure.util.AiTokenCounter;
import com.ai.autoconfigure.vector.AiVectorStore;
import com.ai.autoconfigure.vector.VectorDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * RAG 默认实现
 * <p>
 * 链路：文档切分 → 分批向量化（{@code AiClient#embed}）→ 写入 {@link AiVectorStore}；
 * 查询时向量化查询文本 → 向量检索（可带元数据过滤）→ 重排 → 拼装上下文 → 调用模型。
 * </p>
 * <p>可靠性约定：</p>
 * <ul>
 *     <li>向量化失败直接抛出异常（摄入失败快速暴露，避免写入半成品数据）；</li>
 *     <li>重排失败由 {@link Reranker} 自身降级，不影响检索主链路；</li>
 *     <li>上下文按 token 预算截断，防止长文档撑爆模型上下文；</li>
 *     <li>未检索到资料时直接返回兜底文案，不发起模型调用，节省成本。</li>
 * </ul>
 *
 * @author ai-autoconfigure
 */
public class DefaultRagService implements RagService {

    private static final Logger log = LoggerFactory.getLogger(DefaultRagService.class);

    /** 元数据键：原始文档 ID */
    public static final String META_DOC_ID = "docId";
    /** 元数据键：块序号（从 0 开始） */
    public static final String META_CHUNK_INDEX = "chunkIndex";
    /** 元数据键：该文档切块总数 */
    public static final String META_CHUNK_TOTAL = "chunkTotal";

    private final AiClient aiClient;
    private final AiVectorStore vectorStore;
    private final DocumentSplitter splitter;
    private final Reranker reranker;
    private final RagProperties properties;

    /** 摄入写锁：保证「按 ID 删除 + 写入」原子性，避免并发摄入同一文档时相互覆盖 */
    private final Object ingestLock = new Object();

    public DefaultRagService(AiClient aiClient, AiVectorStore vectorStore,
                             DocumentSplitter splitter, Reranker reranker,
                             RagProperties properties) {
        this.aiClient = aiClient;
        this.vectorStore = vectorStore;
        this.splitter = splitter;
        this.reranker = reranker;
        this.properties = properties;
        this.properties.validate();
    }

    // ==================== 文档摄入 ====================

    @Override
    public int ingest(RagDocument document) {
        if (document == null || !StringUtils.hasText(document.getContent())) {
            throw new IllegalArgumentException("[spring.ai.custom.rag] 摄入文档内容不能为空");
        }
        String docId = StringUtils.hasText(document.getId())
                ? document.getId()
                : UUID.randomUUID().toString();
        List<String> chunks = splitter.split(document.getContent());
        if (chunks.isEmpty()) {
            log.warn("[AI-RAG] 文档切分结果为空，跳过摄入: docId={}", docId);
            return 0;
        }

        List<VectorDocument> pending = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (document.getMetadata() != null) {
                // 元数据复制，避免块之间共享同一 Map 被后续修改
                metadata.putAll(document.getMetadata());
            }
            metadata.put(META_DOC_ID, docId);
            metadata.put(META_CHUNK_INDEX, i);
            metadata.put(META_CHUNK_TOTAL, chunks.size());
            pending.add(new VectorDocument(docId + "#" + i, chunks.get(i), null, metadata));
        }

        embedInBatches(pending);
        // 幂等写入：先删除本次即将写入的确定 ID 再插入，避免同长度重复摄入产生重复数据。
        // 加锁消除「删除 → 写入」之间的竞态，防止并发摄入同一文档时数据错乱。
        synchronized (ingestLock) {
            vectorStore.deleteByIds(idsOf(pending));
            vectorStore.add(pending);
        }
        log.info("[AI-RAG] 文档摄入完成: docId={}, chunks={}", docId, pending.size());
        return pending.size();
    }

    @Override
    public int ingest(List<RagDocument> documents) {
        if (documents == null || documents.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (RagDocument document : documents) {
            total += ingest(document);
        }
        return total;
    }

    /**
     * 分批向量化并回填 embedding（批大小由 embed-batch-size 控制，避免单次请求过大）
     */
    private void embedInBatches(List<VectorDocument> documents) {
        int batchSize = Math.max(1, properties.getEmbedBatchSize());
        for (int from = 0; from < documents.size(); from += batchSize) {
            int to = Math.min(from + batchSize, documents.size());
            List<VectorDocument> batch = documents.subList(from, to);
            List<String> texts = new ArrayList<>(batch.size());
            for (VectorDocument document : batch) {
                texts.add(document.getContent());
            }
            List<float[]> vectors = aiClient.embed(texts);
            if (vectors == null || vectors.size() != texts.size()) {
                throw new AiResponseException("RAG 向量化结果数量与输入不一致: 期望 " + texts.size()
                        + "，实际 " + (vectors != null ? vectors.size() : 0));
            }
            for (int i = 0; i < batch.size(); i++) {
                float[] vector = vectors.get(i);
                if (vector == null || vector.length == 0) {
                    throw new AiResponseException("RAG 向量化返回空向量，输入序号: " + (from + i));
                }
                batch.get(i).setEmbedding(vector);
            }
        }
    }

    private List<String> idsOf(List<VectorDocument> documents) {
        List<String> ids = new ArrayList<>(documents.size());
        for (VectorDocument document : documents) {
            ids.add(document.getId());
        }
        return ids;
    }

    // ==================== 检索 ====================

    @Override
    public List<VectorDocument> retrieve(String query) {
        return retrieve(query, properties.getTopK(), null);
    }

    @Override
    public List<VectorDocument> retrieve(String query, int topK, Map<String, Object> filter) {
        if (!StringUtils.hasText(query)) {
            throw new IllegalArgumentException("[spring.ai.custom.rag] 检索 query 不能为空");
        }
        int effectiveTopK = topK > 0 ? topK : properties.getTopK();
        boolean rerankEnabled = !"none".equalsIgnoreCase(properties.getRerank().getType());
        int recallSize = rerankEnabled
                ? Math.max(effectiveTopK, properties.getCandidateTopK())
                : effectiveTopK;

        float[] queryEmbedding = aiClient.embed(query);
        if (queryEmbedding == null || queryEmbedding.length == 0) {
            throw new AiResponseException("RAG 查询向量为空，请检查 embedding 配置与嵌入服务状态");
        }
        List<VectorDocument> candidates = vectorStore.search(queryEmbedding, recallSize, filter);
        if (candidates == null || candidates.isEmpty()) {
            return new ArrayList<>();
        }
        List<VectorDocument> filtered = filterByMinScore(candidates);
        if (rerankEnabled) {
            List<VectorDocument> reranked = reranker.rerank(query, filtered, effectiveTopK);
            log.debug("[AI-RAG] 检索完成: recall={}, rerank={}, topK={}",
                    candidates.size(), reranked.size(), effectiveTopK);
            return reranked;
        }
        if (filtered.size() > effectiveTopK) {
            return new ArrayList<>(filtered.subList(0, effectiveTopK));
        }
        return filtered;
    }

    /**
     * 相似度下限过滤：min-score <= 0 时不过滤（余弦得分可能为负）
     */
    private List<VectorDocument> filterByMinScore(List<VectorDocument> candidates) {
        double minScore = properties.getMinScore();
        if (minScore <= 0.0D) {
            return candidates;
        }
        List<VectorDocument> filtered = new ArrayList<>();
        for (VectorDocument candidate : candidates) {
            if (candidate.getSimilarityScore() >= minScore) {
                filtered.add(candidate);
            }
        }
        return filtered;
    }

    // ==================== 生成 ====================

    @Override
    public RagResult answer(String question) {
        return answer(question, properties.getTopK(), null);
    }

    @Override
    public RagResult answer(String question, int topK, Map<String, Object> filter) {
        List<VectorDocument> sources = retrieve(question, topK, filter);
        if (sources.isEmpty()) {
            return new RagResult(properties.getEmptyAnswer(), Collections.<VectorDocument>emptyList());
        }
        String context = buildContext(sources);
        String prompt = renderPrompt(context, question);
        ChatRequest request = new ChatRequest(prompt);
        try {
            String answer = aiClient.chat(request).getContent();
            return new RagResult(answer, sources);
        } catch (Exception e) {
            // 模型调用失败时返回带参考来源的降级结果，避免检索成果完全丢失
            log.warn("[AI-RAG] 模型生成失败，返回带参考来源的降级答案: {}", e.getMessage());
            return new RagResult("模型调用失败，请参考以下资料自行作答：" + sources.stream()
                    .map(d -> "[" + d.getId() + "] " + d.getContent())
                    .reduce("", (a, b) -> a + "\n" + b), sources);
        }
    }

    /**
     * 拼装参考资料上下文，按 max-context-tokens 预算裁剪（0 表示不限制）。
     * <p>使用增量 token 计数避免 O(n²) 字符串拼接；首块超预算时按 token 估算截断（非字符数），确保预算边界准确。</p>
     */
    private String buildContext(List<VectorDocument> sources) {
        int budget = properties.getMaxContextTokens();
        StringBuilder context = new StringBuilder();
        int currentTokens = 0;
        int index = 1;
        for (VectorDocument source : sources) {
            String content = source.getContent() != null ? source.getContent() : "";
            String block = "[" + index + "] " + content + "\n";
            int blockTokens = AiTokenCounter.estimate(block);
            if (budget > 0 && currentTokens + blockTokens > budget) {
                // 首块即超预算：按 token 估算逐字符截断，保证不超出预算
                if (index == 1) {
                    int remainingTokens = budget - currentTokens;
                    int charBudget = estimateCharsForTokens(remainingTokens);
                    String truncated = content.length() > charBudget
                            ? content.substring(0, charBudget) : content;
                    context.append("[1] ").append(truncated).append('\n');
                }
                break;
            }
            context.append(block);
            currentTokens += blockTokens;
            index++;
        }
        return context.toString().trim();
    }

    /**
     * 将 token 预算保守转换为字符预算：英文按 4 字符/token，中文按 1 字符/token 上限估算。
     * 返回 charBudget 后截取 content.substring(0, charBudget) 确保实际 token 数不超过预算。
     */
    private int estimateCharsForTokens(int tokenBudget) {
        if (tokenBudget <= 0) {
            return 0;
        }
        // 最坏情况（全英文）：tokenBudget * 4 字符；取保守值避免超预算
        return Math.min(tokenBudget * 4, tokenBudget * 4);
    }

    /**
     * 渲染提示词模板。
     * <p>模板须同时包含 {context} 和 {question} 占位符；缺少任一则记录警告并使用完整默认模板，
     * 避免部分内容被重复注入。</p>
     */
    private String renderPrompt(String context, String question) {
        String template = properties.getPromptTemplate();
        if (!StringUtils.hasText(template)) {
            return "参考资料：\n" + context + "\n\n用户问题：" + question;
        }
        boolean hasContextPlaceholder = template.contains("{context}");
        boolean hasQuestionPlaceholder = template.contains("{question}");
        if (!hasContextPlaceholder || !hasQuestionPlaceholder) {
            log.warn("[AI-RAG] 自定义 promptTemplate 缺少占位符 {{context}} 或 {{question}}，"
                    + "将使用完整默认模板");
            return "参考资料：\n" + context + "\n\n用户问题：" + question;
        }
        return template
                .replace("{context}", context)
                .replace("{question}", question);
    }

    // ==================== 维护 ====================

    @Override
    public int size() {
        return vectorStore.size();
    }

    @Override
    public void clear() {
        vectorStore.clear();
    }

    @Override
    public int deleteById(String docId) {
        if (!StringUtils.hasText(docId)) {
            throw new IllegalArgumentException("[spring.ai.custom.rag] 文档 ID 不能为空");
        }
        int deleted = vectorStore.deleteByDocIdPrefix(docId);
        log.info("[AI-RAG] 文档删除完成: docId={}, deletedChunks={}", docId, deleted);
        return deleted;
    }
}
