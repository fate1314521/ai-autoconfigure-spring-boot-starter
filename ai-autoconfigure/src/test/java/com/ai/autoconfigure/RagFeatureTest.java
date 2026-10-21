package com.ai.autoconfigure;

import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.model.ChatRequest;
import com.ai.autoconfigure.model.ChatResponse;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.RagProperties;
import com.ai.autoconfigure.rag.DefaultRagService;
import com.ai.autoconfigure.rag.DocumentSplitter;
import com.ai.autoconfigure.rag.HttpReranker;
import com.ai.autoconfigure.rag.MmrReranker;
import com.ai.autoconfigure.rag.NoOpReranker;
import com.ai.autoconfigure.rag.RagDocument;
import com.ai.autoconfigure.rag.RagAutoConfiguration;
import com.ai.autoconfigure.rag.RagResult;
import com.ai.autoconfigure.rag.RagService;
import com.ai.autoconfigure.rag.RecursiveCharacterTextSplitter;
import com.ai.autoconfigure.rag.RagRetrievalTool;
import com.ai.autoconfigure.rag.Reranker;
import com.ai.autoconfigure.vector.InMemoryVectorStore;
import com.ai.autoconfigure.vector.VectorDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.stubbing.Answer;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RAG 检索增强功能测试：切分、重排、摄入/检索/问答、权限过滤、配置校验与自动装配
 *
 * @author ai-autoconfigure
 */
class RagFeatureTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AiAutoConfiguration.class, RagAutoConfiguration.class));

    // ==================== 切分 ====================

    @Test
    void splitter_shouldRespectChunkSizeAndOverlap() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            text.append("第").append(i).append("句话描述向量检索的业务含义。");
        }
        RecursiveCharacterTextSplitter splitter = new RecursiveCharacterTextSplitter(60, 10, null);
        List<String> chunks = splitter.split(text.toString());

        assertThat(chunks).hasSizeGreaterThan(1);
        for (String chunk : chunks) {
            assertThat(chunk.length()).isLessThanOrEqualTo(60);
        }
        // 相邻块存在重叠：后一块开头包含前一块末尾 10 个字符
        for (int i = 1; i < chunks.size(); i++) {
            String previous = chunks.get(i - 1);
            String expectedOverlap = previous.substring(previous.length() - 10);
            assertThat(chunks.get(i)).startsWith(expectedOverlap);
        }
    }

    @Test
    void splitter_emptyOrBlankInput_shouldReturnEmptyList() {
        RecursiveCharacterTextSplitter splitter = new RecursiveCharacterTextSplitter(100, 10, null);
        assertThat(splitter.split(null)).isEmpty();
        assertThat(splitter.split("   \n ")).isEmpty();
    }

    @Test
    void splitter_invalidChunkSize_shouldThrow() {
        assertThatThrownBy(() -> new RecursiveCharacterTextSplitter(0, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ragProperties_invalidOverlap_shouldFailFast() {
        RagProperties properties = new RagProperties();
        properties.setChunkSize(100);
        properties.setChunkOverlap(100);
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("chunk-overlap");

        RagProperties httpRerank = new RagProperties();
        httpRerank.getRerank().setType("http");
        assertThatThrownBy(httpRerank::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("base-url");
    }

    // ==================== 重排 ====================

    @Test
    void mmrReranker_shouldPreferDiverseResults() {
        VectorDocument similar = document("a", 0.9D, new float[]{1.0F, 0.0F});
        VectorDocument duplicated = document("b", 0.85D, new float[]{0.99F, 0.01F});
        VectorDocument diverse = document("c", 0.6D, new float[]{0.0F, 1.0F});

        MmrReranker reranker = new MmrReranker(0.5D);
        List<VectorDocument> result = reranker.rerank("query",
                new ArrayList<>(java.util.Arrays.asList(similar, duplicated, diverse)), 2);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getId()).isEqualTo("a");
        // MMR 在 λ=0.5 时应选择与已选结果差异更大的 c 而非几乎重复的 b
        assertThat(result.get(1).getId()).isEqualTo("c");
    }

    @Test
    void noOpReranker_shouldOnlyTruncate() {
        List<VectorDocument> candidates = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            candidates.add(document("d" + i, 1.0D - i * 0.1D, new float[]{1.0F, 0.0F}));
        }
        List<VectorDocument> result = new NoOpReranker().rerank("q", candidates, 2);
        assertThat(result).hasSize(2);
        assertThat(result.get(0).getId()).isEqualTo("d0");
    }

    @Test
    void httpReranker_shouldParseExternalScores() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/rerank", exchange -> {
            String body = "{\"results\":[{\"index\":1,\"relevance_score\":0.95},"
                    + "{\"index\":0,\"relevance_score\":0.42}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            OutputStream out = exchange.getResponseBody();
            out.write(bytes);
            out.close();
        });
        server.start();
        CloseableHttpClient httpClient = HttpClients.createDefault();
        try {
            AiCustomProperties properties = new AiCustomProperties();
            properties.setApiKey("sk-test");
            properties.getRag().getRerank().setType("http");
            properties.getRag().getRerank().setBaseUrl("http://localhost:" + server.getAddress().getPort());
            properties.getRag().getRerank().setModel("rerank-test");

            HttpReranker reranker = new HttpReranker(httpClient, new ObjectMapper(), properties);
            List<VectorDocument> candidates = new ArrayList<>(java.util.Arrays.asList(
                    document("first", 0.8D, new float[]{1.0F, 0.0F}),
                    document("second", 0.7D, new float[]{0.0F, 1.0F})));

            List<VectorDocument> result = reranker.rerank("query", candidates, 2);

            assertThat(result).hasSize(2);
            assertThat(result.get(0).getId()).isEqualTo("second");
            assertThat(result.get(0).getRerankScore()).isEqualTo(0.95D);
        } finally {
            httpClient.close();
            server.stop(0);
        }
    }

    @Test
    void httpReranker_serviceError_shouldFallbackToVectorOrder() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/rerank", exchange -> {
            byte[] bytes = "{\"error\":\"boom\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500, bytes.length);
            OutputStream out = exchange.getResponseBody();
            out.write(bytes);
            out.close();
        });
        server.start();
        CloseableHttpClient httpClient = HttpClients.createDefault();
        try {
            AiCustomProperties properties = new AiCustomProperties();
            properties.getRag().getRerank().setType("http");
            properties.getRag().getRerank().setBaseUrl("http://localhost:" + server.getAddress().getPort());
            properties.getRag().getRerank().setModel("rerank-test");

            HttpReranker reranker = new HttpReranker(httpClient, new ObjectMapper(), properties);
            List<VectorDocument> candidates = new ArrayList<>(java.util.Arrays.asList(
                    document("first", 0.8D, new float[]{1.0F, 0.0F}),
                    document("second", 0.7D, new float[]{0.0F, 1.0F})));

            List<VectorDocument> result = reranker.rerank("query", candidates, 1);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getId()).isEqualTo("first");
        } finally {
            httpClient.close();
            server.stop(0);
        }
    }

    // ==================== 摄入 / 检索 / 问答 ====================

    @Test
    void ragService_shouldIngestRetrieveAndAnswer() {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new NoOpReranker());

        int chunks = ragService.ingest(new RagDocument("doc-apple", "苹果富含维生素C和膳食纤维。", metadata("t1")));
        ragService.ingest(new RagDocument("doc-banana", "香蕉富含钾元素和碳水化合物。", metadata("t2")));

        assertThat(chunks).isEqualTo(1);
        assertThat(ragService.size()).isEqualTo(2);

        List<VectorDocument> hits = ragService.retrieve("苹果");
        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).getContent()).contains("苹果");
        assertThat(hits.get(0).getMetadata()).containsEntry(DefaultRagService.META_DOC_ID, "doc-apple");

        RagResult result = ragService.answer("苹果有什么营养？");
        assertThat(result.getAnswer()).isEqualTo("苹果富含维生素C。");
        assertThat(result.getSources()).isNotEmpty();
    }

    @Test
    void ragService_shouldApplyMetadataFilterForPermissionIsolation() {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new NoOpReranker());

        ragService.ingest(new RagDocument("doc-apple", "苹果富含维生素C和膳食纤维。", metadata("t1")));
        ragService.ingest(new RagDocument("doc-banana", "香蕉富含钾元素和碳水化合物。", metadata("t2")));

        Map<String, Object> filter = new HashMap<>();
        filter.put("tenantId", "t1");
        List<VectorDocument> hits = ragService.retrieve("苹果", 5, filter);

        assertThat(hits).isNotEmpty();
        for (VectorDocument hit : hits) {
            assertThat(hit.getMetadata()).containsEntry("tenantId", "t1");
        }
    }

    @Test
    void ragService_emptyRetrieval_shouldReturnFallbackWithoutCallingModel() {
        AiClient aiClient = mockClient();
        RagService ragService = newService(aiClient, new InMemoryVectorStore(), new NoOpReranker());

        RagResult result = ragService.answer("未知问题");

        assertThat(result.getAnswer()).isEqualTo("抱歉，未检索到相关资料。");
        assertThat(result.getSources()).isEmpty();
        verify(aiClient, never()).chat(any(ChatRequest.class));
    }

    @Test
    void ragService_repeatedIngest_shouldBeIdempotentForSameChunkCount() {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new NoOpReranker());

        RagDocument document = new RagDocument("doc-apple", "苹果富含维生素C和膳食纤维。", metadata("t1"));
        ragService.ingest(document);
        ragService.ingest(document);

        assertThat(ragService.size()).isEqualTo(1);
    }

    @Test
    void ragService_blankQuery_shouldFailFast() {
        AiClient aiClient = mockClient();
        RagService ragService = newService(aiClient, new InMemoryVectorStore(), new NoOpReranker());
        assertThatThrownBy(() -> ragService.retrieve("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ragService_shouldUseMmrRerankerWhenConfigured() {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new MmrReranker(0.7D));

        ragService.ingest(new RagDocument("doc-apple", "苹果富含维生素C和膳食纤维。", metadata("t1")));
        ragService.ingest(new RagDocument("doc-banana", "香蕉富含钾元素和碳水化合物。", metadata("t2")));

        assertThat(ragService.retrieve("苹果")).isNotEmpty();
    }

    // ==================== 自动装配 ====================

    @Test
    void ragDisabledByDefault_shouldNotCreateBeans() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(RagService.class);
                    assertThat(context).doesNotHaveBean(DocumentSplitter.class);
                });
    }

    @Test
    void ragEnabled_shouldCreateBeans() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        "spring.ai.custom.embedding.model-name=text-embedding-3-small",
                        "spring.ai.custom.rag.enable=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(RagService.class);
                    assertThat(context).hasSingleBean(DocumentSplitter.class);
                    assertThat(context).hasSingleBean(Reranker.class);
                    assertThat(context.getBean(Reranker.class)).isInstanceOf(NoOpReranker.class);
                });
    }

    @Test
    void ragEnabledWithMmr_shouldCreateMmrReranker() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        "spring.ai.custom.embedding.model-name=text-embedding-3-small",
                        "spring.ai.custom.rag.enable=true",
                        "spring.ai.custom.rag.rerank.type=mmr",
                        "spring.ai.custom.rag.rerank.lambda=0.6")
                .run(context -> assertThat(context.getBean(Reranker.class)).isInstanceOf(MmrReranker.class));
    }

    @Test
    void ragEnabledWithoutEmbeddingModel_shouldFailFast() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        "spring.ai.custom.rag.enable=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(rootMessages(context.getStartupFailure()))
                            .contains("embedding.model-name");
                });
    }

    // ==================== 文档删除 ====================

    @Test
    void ragService_deleteById_shouldRemoveAllChunksForThatDoc() {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new NoOpReranker());

        ragService.ingest(new RagDocument("doc-alpha", "苹果富含维生素C。", metadata("t1")));
        ragService.ingest(new RagDocument("doc-beta", "香蕉富含钾。", metadata("t2")));
        assertThat(ragService.size()).isEqualTo(2);

        int deleted = ragService.deleteById("doc-alpha");
        assertThat(deleted).isGreaterThan(0);
        assertThat(ragService.size()).isLessThanOrEqualTo(1);
    }

    @Test
    void ragService_deleteById_nonExistent_shouldReturnZero() {
        AiClient aiClient = mockClient();
        RagService ragService = newService(aiClient, new InMemoryVectorStore(), new NoOpReranker());
        assertThat(ragService.deleteById("non-existent-doc")).isZero();
    }

    @Test
    void ragService_deleteById_blank_shouldThrow() {
        AiClient aiClient = mockClient();
        RagService ragService = newService(aiClient, new InMemoryVectorStore(), new NoOpReranker());
        assertThatThrownBy(() -> ragService.deleteById("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ==================== RagRetrievalTool ====================

    @Test
    void retrievalTool_shouldReturnJsonWithSources() throws Exception {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new NoOpReranker());
        ragService.ingest(new RagDocument("doc-apple", "苹果富含维生素C。", metadata("t1")));

        RagRetrievalTool tool = new RagRetrievalTool(ragService, new ObjectMapper());
        assertThat(tool.getName()).isEqualTo("rag_retrieve");
        assertThat(tool.getDescription()).isNotEmpty();

        Map<String, Object> args = new HashMap<>();
        args.put("query", "苹果");
        String result = tool.execute(args);

        assertThat(result).startsWith("{\"hit_count\":");
        assertThat(result).contains("苹果");
    }

    @Test
    void retrievalTool_blankQuery_shouldReturnError() throws Exception {
        AiClient aiClient = mockClient();
        RagService ragService = newService(aiClient, new InMemoryVectorStore(), new NoOpReranker());
        RagRetrievalTool tool = new RagRetrievalTool(ragService, new ObjectMapper());

        Map<String, Object> args = new HashMap<>();
        args.put("query", "   ");
        String result = tool.execute(args);
        assertThat(result).contains("\"error\"");
    }

    @Test
    void retrievalTool_shouldSupportTopKAndFilter() throws Exception {
        AiClient aiClient = mockClient();
        InMemoryVectorStore store = new InMemoryVectorStore();
        RagService ragService = newService(aiClient, store, new NoOpReranker());
        ragService.ingest(new RagDocument("doc-apple", "苹果富含维生素C。", metadata("t1")));
        ragService.ingest(new RagDocument("doc-banana", "香蕉富含钾。", metadata("t2")));

        RagRetrievalTool tool = new RagRetrievalTool(ragService, new ObjectMapper());

        Map<String, Object> args = new HashMap<>();
        args.put("query", "苹果");
        args.put("filter", Collections.singletonMap("tenantId", "t1"));
        String result = tool.execute(args);

        assertThat(result).contains("苹果");
        assertThat(result).doesNotContain("香蕉");
    }

    @Test
    void retrievalTool_autoRegisteredWhenRagEnabled() {
        runner.withPropertyValues(
                        "spring.ai.custom.enable=true",
                        "spring.ai.custom.api-key=sk-test",
                        "spring.ai.custom.base-url=https://api.openai.com/v1",
                        "spring.ai.custom.embedding.model-name=text-embedding-3-small",
                        "spring.ai.custom.rag.enable=true")
                .run(context -> {
                    assertThat(context).hasBean("ragRetrievalTool");
                    assertThat(context.getBean("ragRetrievalTool")).isInstanceOf(RagRetrievalTool.class);
                });
    }

    // ==================== 辅助方法 ====================

    private RagService newService(AiClient aiClient, InMemoryVectorStore store, Reranker reranker) {
        RagProperties properties = new RagProperties();
        properties.setChunkSize(200);
        properties.setChunkOverlap(20);
        properties.setTopK(3);
        properties.setCandidateTopK(10);
        return new DefaultRagService(aiClient, store,
                new RecursiveCharacterTextSplitter(properties.getChunkSize(), properties.getChunkOverlap(),
                        properties.getSeparators()),
                reranker, properties);
    }

    /**
     * 构造确定性向量：按「苹果 / 香蕉」关键词计数，便于验证检索排序
     */
    private AiClient mockClient() {
        AiClient aiClient = mock(AiClient.class);
        Answer<List<float[]>> batchAnswer = invocation -> {
            List<String> texts = invocation.getArgument(0);
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (String text : texts) {
                vectors.add(vectorOf(text));
            }
            return vectors;
        };
        when(aiClient.embed(ArgumentMatchers.<String>anyList())).thenAnswer(batchAnswer);
        when(aiClient.embed(anyString())).thenAnswer(invocation -> vectorOf(invocation.getArgument(0)));
        when(aiClient.chat(any(ChatRequest.class))).thenReturn(new ChatResponse("苹果富含维生素C。"));
        return aiClient;
    }

    private float[] vectorOf(String text) {
        double apple = count(text, "苹果");
        double banana = count(text, "香蕉");
        return new float[]{
                (float) (apple > 0 ? apple : 0.01D),
                (float) (banana > 0 ? banana : 0.01D)
        };
    }

    private int count(String text, String keyword) {
        if (text == null) {
            return 0;
        }
        int count = 0;
        int index = text.indexOf(keyword);
        while (index >= 0) {
            count++;
            index = text.indexOf(keyword, index + keyword.length());
        }
        return count;
    }

    private Map<String, Object> metadata(String tenantId) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("tenantId", tenantId);
        return metadata;
    }

    private VectorDocument document(String id, double score, float[] embedding) {
        VectorDocument document = new VectorDocument(id, "content-" + id, embedding,
                new HashMap<>(Collections.singletonMap("docId", id)));
        document.setSimilarityScore(score);
        return document;
    }

    private String rootMessages(Throwable failure) {
        StringBuilder messages = new StringBuilder();
        Throwable current = failure;
        while (current != null) {
            messages.append(current.getMessage()).append("\n");
            current = current.getCause();
        }
        return messages.toString();
    }
}
