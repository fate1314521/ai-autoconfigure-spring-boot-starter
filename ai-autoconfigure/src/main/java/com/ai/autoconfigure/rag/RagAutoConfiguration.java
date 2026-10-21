package com.ai.autoconfigure.rag;

import com.ai.autoconfigure.AiAutoConfiguration;
import com.ai.autoconfigure.client.AiClient;
import com.ai.autoconfigure.properties.AiCustomProperties;
import com.ai.autoconfigure.properties.RagProperties;
import com.ai.autoconfigure.vector.AiEmbeddingAdapter;
import com.ai.autoconfigure.vector.AiVectorStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * RAG 检索增强自动配置
 * <p>
 * 仅在 {@code spring.ai.custom.rag.enable=true} 且已装配 {@link AiClient} 时生效，
 * 默认关闭，对既有业务零影响。装配三个可覆盖的组件：
 * <ul>
 *     <li>{@link DocumentSplitter}：文档切分（默认按分隔符优先级的递归字符切分）；</li>
 *     <li>{@link Reranker}：重排（none / mmr / http，由 rag.rerank.type 选择）；</li>
 *     <li>{@link RagService}：统一门面（摄入 / 检索 / 问答）。</li>
 * </ul>
 * 三者均带 {@code @ConditionalOnMissingBean}，业务方注册自定义 Bean 即可替换默认实现。
 * 向量化复用 {@link AiClient#embed}，向量存储复用 {@link AiVectorStore}，
 * 不重复实现切分、向量化与检索轮子。
 * </p>
 * <p>注：Spring Boot 2.7 的 {@code @ConditionalOnProperty} 不可重复，
 * 因此开关条件通过嵌套配置类叠加。</p>
 *
 * @author ai-autoconfigure
 */
@AutoConfiguration(after = AiAutoConfiguration.class)
@ConditionalOnProperty(prefix = "spring.ai.custom", name = "enable", havingValue = "true")
@EnableConfigurationProperties(AiCustomProperties.class)
public class RagAutoConfiguration {

    /**
     * RAG 组件装配：rag.enable=true 且上下文存在 AiClient 时生效
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "spring.ai.custom.rag", name = "enable", havingValue = "true")
    @ConditionalOnBean(AiClient.class)
    static class RagComponentsConfiguration {

        /**
         * 文档切分器：默认递归字符切分（块大小 / 重叠 / 分隔符优先级均可配置）
         */
        @Bean
        @ConditionalOnMissingBean(DocumentSplitter.class)
        public DocumentSplitter ragDocumentSplitter(AiCustomProperties properties) {
            RagProperties rag = properties.getRag();
            rag.validate();
            return new RecursiveCharacterTextSplitter(rag.getChunkSize(), rag.getChunkOverlap(),
                    rag.getSeparators());
        }

        /**
         * 重排器：按 rag.rerank.type 选择实现
         * <ul>
         *     <li>none（默认）：保持向量相似度顺序</li>
         *     <li>mmr：MMR 相关性与多样性平衡</li>
         *     <li>http：调用外部重排服务，复用共享 HTTP 客户端与全局鉴权配置</li>
         * </ul>
         */
        @Bean
        @ConditionalOnMissingBean(Reranker.class)
        public Reranker ragReranker(AiCustomProperties properties,
                                    ObjectProvider<CloseableHttpClient> httpClientProvider,
                                    ObjectProvider<ObjectMapper> objectMapperProvider) {
            RagProperties rag = properties.getRag();
            rag.validate();
            String type = rag.getRerank().getType();
            if ("mmr".equalsIgnoreCase(type)) {
                return new MmrReranker(rag.getRerank().getLambda());
            }
            if ("http".equalsIgnoreCase(type)) {
                CloseableHttpClient httpClient = httpClientProvider.getIfAvailable();
                if (httpClient == null) {
                    throw new IllegalStateException(
                            "[spring.ai.custom.rag] rerank.type=http 需要可用的 CloseableHttpClient，"
                                    + "请确认 spring.ai.custom.enable=true 且 HTTP 客户端未被排除");
                }
                return new HttpReranker(httpClient,
                        objectMapperProvider.getIfAvailable(ObjectMapper::new), properties);
            }
            return new NoOpReranker();
        }

        /**
         * RAG 门面：摄入 / 检索 / 问答 / 文档删除
         * <p>启动时校验：RAG 依赖向量化能力，缺少 embedding 配置或厂商不支持 embeddings 协议时快速失败，
         * 避免运行期摄入阶段才暴露错误。</p>
         */
        @Bean
        @ConditionalOnMissingBean(RagService.class)
        public RagService ragService(AiClient aiClient,
                                     AiVectorStore aiVectorStore,
                                     AiCustomProperties properties,
                                     ObjectProvider<AiEmbeddingAdapter> embeddingAdapterProvider,
                                     ObjectProvider<DocumentSplitter> splitterProvider,
                                     ObjectProvider<Reranker> rerankerProvider) {
            RagProperties rag = properties.getRag();
            rag.validate();
            if (properties.getEmbedding() == null || !properties.getEmbedding().isEnable()
                    || !StringUtils.hasText(properties.getEmbedding().getModelName())) {
                throw new IllegalStateException("[spring.ai.custom.rag] 启用 RAG 需要配置 "
                        + "spring.ai.custom.embedding.model-name（文档与查询均需向量化）");
            }
            if (embeddingAdapterProvider.getIfAvailable() == null) {
                throw new IllegalStateException("[spring.ai.custom.rag] 当前 provider=" + properties.getProvider()
                        + " 无内置 embeddings 协议（DeepSeek 及自定义厂商），"
                        + "请注册 AiEmbeddingAdapter Bean 对接兼容的嵌入服务");
            }
            DocumentSplitter splitter = splitterProvider.getIfAvailable(
                    () -> new RecursiveCharacterTextSplitter(rag.getChunkSize(), rag.getChunkOverlap(),
                            rag.getSeparators()));
            Reranker reranker = rerankerProvider.getIfAvailable(NoOpReranker::new);
            return new DefaultRagService(aiClient, aiVectorStore, splitter, reranker, rag);
        }

        /**
         * RAG 检索工具：将 retrieve 封装为 function-calling 工具，
         * 使 Agent 可在对话中自主触发知识库检索。
         * <p>同名业务工具可通过 {@code @Bean} 注册自己的 RagRetrievalTool 来覆盖。</p>
         */
        @Bean
        @ConditionalOnMissingBean(name = "ragRetrievalTool")
        public RagRetrievalTool ragRetrievalTool(RagService ragService, ObjectProvider<ObjectMapper> objectMapperProvider) {
            return new RagRetrievalTool(ragService, objectMapperProvider.getIfAvailable(ObjectMapper::new));
        }
    }
}
