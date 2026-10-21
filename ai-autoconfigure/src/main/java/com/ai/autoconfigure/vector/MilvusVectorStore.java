package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.VectorStoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 Milvus 的向量存储实现
 * <p>
 * 依赖前置条件：
 * <ul>
 *     <li>classpath 存在 Milvus Java SDK（{@code io.milvus:milvus-sdk-java}）</li>
 *     <li>Milvus 服务已启动，host:port 可连接</li>
 * </ul>
 * </p>
 * <p>为避免强依赖（SDK 缺失导致类加载失败），本类采用反射调用 Milvus SDK。
 * 业务方引入 Milvus SDK 后自动生效；未引入时条件配置不会创建此 Bean。</p>
 *
 * @author ai-autoconfigure
 */
public class MilvusVectorStore implements AiVectorStore {

    private static final Logger log = LoggerFactory.getLogger(MilvusVectorStore.class);

    private final VectorStoreProperties properties;
    private final ObjectMapper objectMapper;

    /** Milvus SDK 客户端实例（通过反射创建） */
    private final Object milvusClient;

    public MilvusVectorStore(VectorStoreProperties properties) {
        this.properties = properties;
        this.objectMapper = new ObjectMapper();
        this.milvusClient = createClient();
    }

    /** 通过反射创建 MilvusClient（避免编译期强依赖） */
    private Object createClient() {
        String host = properties.getMilvusHost();
        if (host == null || host.isEmpty()) {
            throw new IllegalStateException(
                    "[spring.ai.custom] vector-store.milvus-host 不能为空（例如 localhost:19530）");
        }
        try {
            Class<?> clientClass = Class.forName("io.milvus.v2.client.MilvusClientV2");
            // MilvusClientV2(clientConfig)
            Class<?> configClass = Class.forName("io.milvus.v2.client.ConnectConfig");
            Object config = configClass.getDeclaredConstructor().newInstance();
            // config.setConnectTimeoutMs(milvusConnectTimeout) — 配置化超时
            int timeout = properties.getMilvusConnectTimeout();
            try {
                configClass.getMethod("setConnectTimeoutMs", int.class).invoke(config, timeout);
            } catch (NoSuchMethodException ignored) {}
            // config.setUri(host)
            configClass.getMethod("setUri", String.class).invoke(config, host);
            // config.setDatabase(milvusDatabase) — 接线 milvusDatabase 配置项
            String database = properties.getMilvusDatabase();
            if (database != null && !database.isEmpty()) {
                try {
                    configClass.getMethod("setDatabaseName", String.class).invoke(config, database);
                } catch (NoSuchMethodException ignored) {
                    // 旧版 SDK 可能没有此方法，静默跳过
                }
            }
            return clientClass.getDeclaredConstructor(configClass).newInstance(config);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Milvus SDK 初始化失败，请确认已引入 milvus-sdk-java 依赖: " + e.getMessage(), e);
        }
    }

    /**
     * 转义 Milvus filter 表达式中的双引号（防止表达式注入）。
     * 业务方传入的 filter 键值若包含 " 或 \ 等特殊字符，
     * 转义后再拼接到 metadata["key"] == "value" 表达式中。
     */
    private static String escapeMilvusFilterValue(Object value) {
        if (value == null) return "";
        String s = value.toString();
        // Milvus filter 表达式中双引号和反斜杠需要转义
        StringBuilder sb = new StringBuilder(s.length() + 4);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else sb.append(c);
        }
        return sb.toString();
    }

    @Override
    public void add(VectorDocument document) {
        List<VectorDocument> list = new ArrayList<>();
        list.add(document);
        add(list);
    }

    @Override
    public void add(List<VectorDocument> documents) {
        try {
            ensureCollection();

            Class<?> clientClass = milvusClient.getClass();
            String collection = properties.getMilvusCollection();

            // 构建 InsertWrapper
            Class<?> insertReqClass = Class.forName("io.milvus.v2.service.collection.request.InsertReq");
            Object insertReq = insertReqClass.getDeclaredConstructor().newInstance();
            insertReqClass.getMethod("setCollectionName", String.class).invoke(insertReq, collection);

            // 构建 rows：List<Map<String, Object>>
            List<Map<String, Object>> rows = new ArrayList<>();
            for (VectorDocument doc : documents) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", doc.getId());
                row.put("content", doc.getContent());
                row.put("embedding", floatArrayToList(doc.getEmbedding()));
                row.put("metadata", doc.getMetadata() != null ? doc.getMetadata() : new HashMap<>());
                rows.add(row);
            }
            insertReqClass.getMethod("setData", List.class).invoke(insertReq, rows);

            // 执行 insert
            Class<?> respClass = Class.forName("io.milvus.v2.service.collection.response.InsertResp");
            clientClass.getMethod("insert", insertReqClass).invoke(milvusClient, insertReq);
            log.debug("[AI-VECTOR-MILVUS] insert 成功: count={}", documents.size());
        } catch (Exception e) {
            log.error("[AI-VECTOR-MILVUS] add 失败: error={}", e.getMessage());
            throw new RuntimeException("MilvusVectorStore add 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK) {
        return search(queryEmbedding, topK, null);
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK, Map<String, Object> filter) {
        try {
            ensureCollection();

            Class<?> clientClass = milvusClient.getClass();
            String collection = properties.getMilvusCollection();

            // Build SearchReq
            Class<?> searchReqClass = Class.forName("io.milvus.v2.service.collection.request.SearchReq");
            Object searchReq = searchReqClass.getDeclaredConstructor().newInstance();
            searchReqClass.getMethod("setCollectionName", String.class).invoke(searchReq, collection);
            searchReqClass.getMethod("setData", List.class).invoke(searchReq,
                    java.util.Collections.singletonList(floatArrayToList(queryEmbedding)));
            searchReqClass.getMethod("setTopK", int.class).invoke(searchReq, topK);
            // 显式声明需要返回的字段，否则默认只返回主键，导致 content/metadata 为空
            try {
                searchReqClass.getMethod("setOutputFields", List.class)
                        .invoke(searchReq, java.util.Arrays.asList("content", "metadata"));
            } catch (NoSuchMethodException ignored) {
                // 旧版本 SDK 无此方法，保持默认行为
            }

            // Filter 表达式（对字符串值进行转义防止表达式注入）
            if (filter != null && !filter.isEmpty()) {
                StringBuilder expr = new StringBuilder();
                boolean first = true;
                for (Map.Entry<String, Object> entry : filter.entrySet()) {
                    if (!first) expr.append(" && ");
                    if (entry.getValue() instanceof String) {
                        expr.append("metadata[\"").append(escapeMilvusFilterValue(entry.getKey())).append("\"] == \"")
                                .append(escapeMilvusFilterValue(entry.getValue())).append("\"");
                    } else {
                        expr.append("metadata[\"").append(escapeMilvusFilterValue(entry.getKey())).append("\"] == ")
                                .append(entry.getValue());
                    }
                    first = false;
                }
                searchReqClass.getMethod("setFilter", String.class).invoke(searchReq, expr.toString());
            }

            // Execute search
            Object resp = clientClass.getMethod("search", searchReqClass).invoke(milvusClient, searchReq);

            // Parse response: List<List<SearchResultWrapper>>
            java.util.List<?> results = (java.util.List<?>) resp.getClass()
                    .getMethod("getSearchResults").invoke(resp);
            List<VectorDocument> documents = new ArrayList<>();
            if (results != null && !results.isEmpty()) {
                java.util.List<?> first = (java.util.List<?>) results.get(0);
                if (first != null) {
                    for (Object hit : first) {
                        try {
                            String id = (String) hit.getClass().getMethod("getId").invoke(hit);
                            Object entity = hit.getClass().getMethod("getEntity").invoke(hit);
                            String content = "";
                            Map<String, Object> metadata = new HashMap<>();
                            if (entity instanceof Map) {
                                Map<?, ?> entityMap = (Map<?, ?>) entity;
                                Object contentObj = entityMap.get("content");
                                content = contentObj != null ? contentObj.toString() : "";
                                Object metaObj = entityMap.get("metadata");
                                if (metaObj instanceof Map) {
                                    metadata = new HashMap<>((Map<String, Object>) metaObj);
                                }
                            }
                            VectorDocument document = new VectorDocument(id, content, null, metadata);
                            // 回填相似度得分：RAG 的 min-score 过滤与 MMR 重排依赖此字段
                            Double score = readScore(hit);
                            if (score != null) {
                                document.setSimilarityScore(score);
                            }
                            documents.add(document);
                        } catch (Exception e) {
                            log.warn("[AI-VECTOR-MILVUS] 解析 search result 失败: {}", e.getMessage());
                        }
                    }
                }
            }
            return documents;
        } catch (Exception e) {
            log.error("[AI-VECTOR-MILVUS] search 失败: error={}", e.getMessage());
            throw new RuntimeException("MilvusVectorStore search 失败: " + e.getMessage(), e);
        }
    }

    /**
     * 读取搜索命中结果的相似度得分（反射兼容不同 SDK 版本）：
     * 优先 {@code getScore()}，其次 {@code getDistance()}。
     * <p>L2 模式下 SDK 返回的是距离（越小越相似），换算为 {@code 1/(1+d)} 保证「越大越相似」；
     * cosine / IP 模式 SDK 已返回相似度，直接使用。</p>
     */
    private Double readScore(Object hit) {
        try {
            Object value;
            try {
                value = hit.getClass().getMethod("getScore").invoke(hit);
            } catch (NoSuchMethodException e) {
                value = hit.getClass().getMethod("getDistance").invoke(hit);
            }
            if (value == null) {
                return null;
            }
            double raw = ((Number) value).doubleValue();
            if ("l2".equalsIgnoreCase(properties.getSimilarity())) {
                return 1.0D / (1.0D + Math.max(0.0D, raw));
            }
            return raw;
        } catch (Exception e) {
            log.debug("[AI-VECTOR-MILVUS] 未获取到命中得分: {}", e.getMessage());
            return null;
        }
    }

    @Override
    public boolean deleteById(String id) {
        try {
            String expr = "id == \"" + escapeMilvusFilterValue(id) + "\"";
            doDelete(expr);
            return true;
        } catch (Exception e) {
            log.error("[AI-VECTOR-MILVUS] deleteById 失败: id={}, error={}", id, e.getMessage());
            return false;
        }
    }

    @Override
    public int deleteByIds(List<String> ids) {
        try {
            StringBuilder expr = new StringBuilder();
            expr.append("id in [");
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) expr.append(", ");
                expr.append("\"").append(escapeMilvusFilterValue(ids.get(i))).append("\"");
            }
            expr.append("]");
            doDelete(expr.toString());
            return ids.size();
        } catch (Exception e) {
            log.error("[AI-VECTOR-MILVUS] deleteByIds 失败: count={}, error={}", ids.size(), e.getMessage());
            return 0;
        }
    }

    @Override
    public int deleteByDocIdPrefix(String docIdPrefix) {
        if (!StringUtils.hasText(docIdPrefix)) {
            return 0;
        }
        try {
            // Milvus 不支持 LIKE，先查询所有匹配前缀的 ID，再批量删除
            String collection = properties.getMilvusCollection();
            Class<?> clientClass = milvusClient.getClass();
            // 查询全部（不设 filter）获取 id 字段
            Class<?> queryReqClass = Class.forName("io.milvus.v2.service.collection.request.QueryReq");
            Object queryReq = queryReqClass.getDeclaredConstructor().newInstance();
            queryReqClass.getMethod("setCollectionName", String.class).invoke(queryReq, collection);
            queryReqClass.getMethod("setFilter", String.class).invoke(queryReq, "");
            queryReqClass.getMethod("setOutputFields", List.class).invoke(queryReq, java.util.Arrays.asList("id"));
            queryReqClass.getMethod("setLimit", int.class).invoke(queryReq, 10000);

            Class<?> queryRespClass = (Class<?>) clientClass.getMethod("query", queryReqClass).getReturnType();
            Object queryResp = clientClass.getMethod("query", queryReqClass).invoke(milvusClient, queryReq);

            // 从响应中提取 id 列表（Milvus v2 QueryResp 通过 getEntities() 返回 List<Map>）
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> entities = (List<Map<String, Object>>)
                    queryRespClass.getMethod("getEntities").invoke(queryResp);
            List<String> matchingIds = new ArrayList<>();
            if (entities != null) {
                for (Map<String, Object> entity : entities) {
                    Object idVal = entity.get("id");
                    if (idVal != null && idVal.toString().startsWith(docIdPrefix)) {
                        matchingIds.add(idVal.toString());
                    }
                }
            }
            if (matchingIds.isEmpty()) {
                return 0;
            }
            // 批量删除
            StringBuilder expr = new StringBuilder();
            expr.append("id in [");
            for (int i = 0; i < matchingIds.size(); i++) {
                if (i > 0) expr.append(", ");
                expr.append("\"").append(escapeMilvusFilterValue(matchingIds.get(i))).append("\"");
            }
            expr.append("]");
            doDelete(expr.toString());
            return matchingIds.size();
        } catch (Exception e) {
            log.error("[AI-VECTOR-MILVUS] deleteByDocIdPrefix 失败: prefix={}, error={}", docIdPrefix, e.getMessage());
            return 0;
        }
    }

    @Override
    public int size() {
        try {
            ensureCollection();
            Class<?> clientClass = milvusClient.getClass();
            String collection = properties.getMilvusCollection();

            // Milvus v2 无原生 count API，通过 Query + 大 limit 近似计数
            // 集合超过 SIZE_LIMIT 条时返回 SIZE_LIMIT 作为上限
            int sizeLimit = 10000;
            Class<?> queryReqClass = Class.forName("io.milvus.v2.service.collection.request.QueryReq");
            Object queryReq = queryReqClass.getDeclaredConstructor().newInstance();
            queryReqClass.getMethod("setCollectionName", String.class).invoke(queryReq, collection);
            queryReqClass.getMethod("setFilter", String.class).invoke(queryReq, "");
            queryReqClass.getMethod("setLimit", int.class).invoke(queryReq, sizeLimit);
            queryReqClass.getMethod("setOutputFields", List.class)
                    .invoke(queryReq, java.util.Collections.singletonList("id"));

            Object resp = clientClass.getMethod("query", queryReqClass).invoke(milvusClient, queryReq);
            java.util.List<?> results = (java.util.List<?>) resp.getClass()
                    .getMethod("getQueryResults").invoke(resp);
            if (results == null) return 0;
            // 如果返回 sizeLimit 条，说明可能还有更多，返回 sizeLimit 作为上限
            return results.size();
        } catch (Exception e) {
            log.warn("[AI-VECTOR-MILVUS] size 查询失败: {}", e.getMessage());
            return 0;
        }
    }

    private void doDelete(String expr) throws Exception {
        Class<?> clientClass = milvusClient.getClass();
        String collection = properties.getMilvusCollection();

        Class<?> deleteReqClass = Class.forName("io.milvus.v2.service.collection.request.DeleteReq");
        Object deleteReq = deleteReqClass.getDeclaredConstructor().newInstance();
        deleteReqClass.getMethod("setCollectionName", String.class).invoke(deleteReq, collection);
        deleteReqClass.getMethod("setFilter", String.class).invoke(deleteReq, expr);

        clientClass.getMethod("delete", deleteReqClass).invoke(milvusClient, deleteReq);
    }

    @Override
    public void clear() {
        try {
            // 删除并重建集合
            Class<?> clientClass = milvusClient.getClass();
            String collection = properties.getMilvusCollection();
            clientClass.getMethod("dropCollection", String.class).invoke(milvusClient, collection);
            log.info("[AI-VECTOR-MILVUS] 已删除 collection: {}", collection);
            ensureCollection();
        } catch (Exception e) {
            log.error("[AI-VECTOR-MILVUS] clear 失败: error={}", e.getMessage());
        }
    }

    /** 确保 collection 存在（反射调用） */
    private synchronized void ensureCollection() throws Exception {
        Class<?> clientClass = milvusClient.getClass();
        String collection = properties.getMilvusCollection();
        int dimension = properties.getDimension();

        // HasCollectionReq
        Class<?> hasReqClass = Class.forName("io.milvus.v2.service.collection.request.HasCollectionReq");
        Object hasReq = hasReqClass.getDeclaredConstructor().newInstance();
        hasReqClass.getMethod("setCollectionName", String.class).invoke(hasReq, collection);
        Boolean exists = (Boolean) clientClass.getMethod("hasCollection", hasReqClass).invoke(milvusClient, hasReq);
        if (Boolean.TRUE.equals(exists)) {
            return;
        }

        // CreateCollectionReq
        Class<?> createReqClass = Class.forName("io.milvus.v2.service.collection.request.CreateCollectionReq");
        Object createReq = createReqClass.getDeclaredConstructor().newInstance();
        createReqClass.getMethod("setCollectionName", String.class).invoke(createReq, collection);
        createReqClass.getMethod("setDimension", int.class).invoke(createReq, dimension);

        // 可选：向量字段名
        try {
            createReqClass.getMethod("setVectorFieldName", String.class)
                    .invoke(createReq, "embedding");
        } catch (NoSuchMethodException ignored) {}
        // 可选：距离度量类型（与 vector-store.similarity 配置保持一致）
        try {
            createReqClass.getMethod("setMetricType", String.class)
                    .invoke(createReq, milvusMetricType());
        } catch (NoSuchMethodException ignored) {}

        clientClass.getMethod("createCollection", createReqClass).invoke(milvusClient, createReq);
        log.info("[AI-VECTOR-MILVUS] 已创建 collection: {}, dimension={}", collection, dimension);
    }

    /** 将 similarity 配置映射为 Milvus metricType：cosine → COSINE，l2 → L2，dot → IP */
    private String milvusMetricType() {
        String similarity = properties.getSimilarity();
        if ("l2".equalsIgnoreCase(similarity)) {
            return "L2";
        }
        if ("dot".equalsIgnoreCase(similarity)) {
            return "IP";
        }
        return "COSINE";
    }

    private List<Float> floatArrayToList(float[] vector) {
        List<Float> list = new ArrayList<>(vector.length);
        for (float v : vector) {
            list.add(v);
        }
        return list;
    }
}
