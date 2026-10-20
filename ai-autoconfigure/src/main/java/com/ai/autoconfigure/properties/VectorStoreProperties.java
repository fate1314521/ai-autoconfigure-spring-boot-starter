package com.ai.autoconfigure.properties;

/**
 * 向量存储配置
 * <p>
 * 绑定前缀: spring.ai.custom.vector-store
 * <p>type 取值: memory(默认) / redis / pgvector / milvus
 * <br>不同类型的连接配置需通过各自系统属性（RedisTemplate / JDBC DataSource / MilvusServiceClient）或额外属性类注入。</p>
 *
 * @author ai-autoconfigure
 */
public class VectorStoreProperties {

    /** 向量存储类型: memory / redis / pgvector / milvus */
    private String type = "memory";

    /** 向量索引/集合名称（不同类型含义不同：Redis 的 key 前缀、PGVector 的表名、Milvus 的 collection 名） */
    private String collectionName = "ai_vector_store";

    /** 向量维度（创建集合/索引时使用，取决于嵌入模型输出维度） */
    private int dimension = 1536;

    /** 相似度算法: cosine(默认) / l2 / dot */
    private String similarity = "cosine";

    /** Redis key 前缀（仅 redis 类型生效） */
    private String redisKeyPrefix = "spring:ai:custom:vector:";

    /** PGVector 表名（仅 pgvector 类型生效） */
    private String pgTable = "ai_vector_store";

    /** PGVector 嵌入列名 */
    private String pgVectorColumn = "embedding";

    /** PGVector 元数据列名（JSONB） */
    private String pgMetadataColumn = "metadata";

    /** Milvus collection 名 */
    private String milvusCollection = "ai_vector_store";

    /** Milvus host（连接字符串，如 localhost:19530） */
    private String milvusHost;

    /** Milvus database 名 */
    private String milvusDatabase = "default";

    /** Milvus 连接超时毫秒数（默认 3000） */
    private int milvusConnectTimeout = 3000;

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getCollectionName() {
        return collectionName;
    }

    public void setCollectionName(String collectionName) {
        this.collectionName = collectionName;
    }

    public int getDimension() {
        return dimension;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }

    public String getSimilarity() {
        return similarity;
    }

    public void setSimilarity(String similarity) {
        this.similarity = similarity;
    }

    public String getRedisKeyPrefix() {
        return redisKeyPrefix;
    }

    public void setRedisKeyPrefix(String redisKeyPrefix) {
        this.redisKeyPrefix = redisKeyPrefix;
    }

    public String getPgTable() {
        return pgTable;
    }

    public void setPgTable(String pgTable) {
        this.pgTable = pgTable;
    }

    public String getPgVectorColumn() {
        return pgVectorColumn;
    }

    public void setPgVectorColumn(String pgVectorColumn) {
        this.pgVectorColumn = pgVectorColumn;
    }

    public String getPgMetadataColumn() {
        return pgMetadataColumn;
    }

    public void setPgMetadataColumn(String pgMetadataColumn) {
        this.pgMetadataColumn = pgMetadataColumn;
    }

    public String getMilvusCollection() {
        return milvusCollection;
    }

    public void setMilvusCollection(String milvusCollection) {
        this.milvusCollection = milvusCollection;
    }

    public String getMilvusHost() {
        return milvusHost;
    }

    public void setMilvusHost(String milvusHost) {
        this.milvusHost = milvusHost;
    }

    public String getMilvusDatabase() {
        return milvusDatabase;
    }

    public void setMilvusDatabase(String milvusDatabase) {
        this.milvusDatabase = milvusDatabase;
    }

    public int getMilvusConnectTimeout() {
        return milvusConnectTimeout;
    }

    public void setMilvusConnectTimeout(int milvusConnectTimeout) {
        this.milvusConnectTimeout = milvusConnectTimeout;
    }
}
