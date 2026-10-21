package com.ai.autoconfigure.vector;

import com.ai.autoconfigure.properties.VectorStoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Based on PostgreSQL + pgvector extension.
 *
 * Prerequisites:
 * 1. classpath includes JDBC DataSource (e.g. spring-boot-starter-jdbc)
 * 2. PostgreSQL has pgvector extension installed (CREATE EXTENSION IF NOT EXISTS vector)
 * 3. Spring Boot auto-configures DataSource bean
 *
 * Uses reflection for getConnection() to support both javax.sql.DataSource (Boot 2)
 * and jakarta.sql.DataSource (Boot 3) without compile-time dependency.
 */
public class PgVectorStore implements AiVectorStore {

    private static final Logger log = LoggerFactory.getLogger(PgVectorStore.class);

    /** PostgreSQL 标识符合法字符：字母/下划线开头 + 字母数字下划线 */
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");

    private final Object dataSource;
    private final VectorStoreProperties properties;
    private final ObjectMapper objectMapper;

    /** volatile 保证跨线程可见性：ensureTable 完成后其他线程立即看到 tableEnsured 值 */
    private volatile int tableEnsured = 0;

    public PgVectorStore(Object dataSource, VectorStoreProperties properties) {
        this.dataSource = dataSource;
        this.properties = properties;
        this.objectMapper = new ObjectMapper();
        // 构造时快速校验配置合法性（防止 SQL 注入）
        validatePgIdentifiers();
    }

    /**
     * 校验 PostgreSQL 标识符（表名/列名）是否安全。
     * 仅允许 [a-zA-Z_][a-zA-Z0-9_]* 格式，拒绝任何包含分号、引号、注释符等危险字符的输入。
     * 配置非法时立即抛出 IllegalArgumentException，防止运行时 SQL 注入。
     */
    private void validatePgIdentifiers() {
        checkIdentifier(properties.getPgTable(), "pg-table");
        checkIdentifier(properties.getPgVectorColumn(), "pg-vector-column");
        checkIdentifier(properties.getPgMetadataColumn(), "pg-metadata-column");
    }

    private static void checkIdentifier(String value, String configKey) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException(
                    "[spring.ai.custom] vector-store.pg." + configKey + " 不能为空");
        }
        if (!IDENTIFIER_PATTERN.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "[spring.ai.custom] vector-store.pg." + configKey
                            + "='" + value + "' 包含非法字符，仅允许 [a-zA-Z_][a-zA-Z0-9_]* 格式");
        }
    }

    /** 通过反射调用 DataSource.getConnection()，兼容 javax.sql 和 jakarta.sql */
    private Connection getConnection() throws SQLException {
        try {
            Method method = dataSource.getClass().getMethod("getConnection");
            Object connection = method.invoke(dataSource);
            return (Connection) connection;
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof SQLException) {
                throw (SQLException) cause;
            }
            throw new SQLException("Failed to get connection via reflection: " + cause.getMessage(), cause);
        }
    }

    private synchronized void ensureTable() throws SQLException {
        int dimension = properties.getDimension();
        if (tableEnsured == dimension) {
            return;
        }
        try (Connection conn = getConnection()) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE EXTENSION IF NOT EXISTS vector");
            }
            String table = properties.getPgTable();
            String vCol = properties.getPgVectorColumn();
            String mCol = properties.getPgMetadataColumn();
            String createSql = "CREATE TABLE IF NOT EXISTS " + table + " (" +
                    "id TEXT PRIMARY KEY, " +
                    "content TEXT, " +
                    vCol + " vector(" + dimension + "), " +
                    mCol + " JSONB DEFAULT '{}')";
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(createSql);
            }
            tableEnsured = dimension;
            log.info("[AI-VECTOR-PG] table ready: {}, dim={}", table, dimension);
        }
    }

    private String toPgVectorString(float[] vector) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private float[] fromPgVectorString(String pgVector, int dimension) {
        if (pgVector == null || pgVector.isEmpty()) return new float[0];
        String trimmed = pgVector.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        String[] parts = trimmed.split(",");
        float[] vector = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { vector[i] = Float.parseFloat(parts[i].trim()); } catch (NumberFormatException ignored) {}
        }
        return vector;
    }

    @Override
    public void add(VectorDocument document) {
        try {
            ensureTable();
            String table = properties.getPgTable();
            String vCol = properties.getPgVectorColumn();
            String mCol = properties.getPgMetadataColumn();
            String upsertSql = "INSERT INTO " + table + " (id, content, " + vCol + ", " + mCol + ") " +
                    "VALUES (?, ?, ?::vector, CAST(? AS jsonb)) " +
                    "ON CONFLICT (id) DO UPDATE SET " +
                    "content = EXCLUDED.content, " + vCol + " = EXCLUDED." + vCol + ", " + mCol + " = EXCLUDED." + mCol;
            try (Connection conn = getConnection();
                 PreparedStatement ps = conn.prepareStatement(upsertSql)) {
                ps.setString(1, document.getId());
                ps.setString(2, document.getContent());
                ps.setString(3, toPgVectorString(document.getEmbedding()));
                ps.setString(4, objectMapper.writeValueAsString(
                        document.getMetadata() != null ? document.getMetadata() : new HashMap<String, Object>()));
                ps.executeUpdate();
            }
        } catch (Exception e) {
            log.error("[AI-VECTOR-PG] add failed: id={}, err={}", document.getId(), e.getMessage());
            throw new RuntimeException("PgVectorStore add failed", e);
        }
    }

    @Override
    public void add(List<VectorDocument> documents) {
        for (VectorDocument doc : documents) add(doc);
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK) {
        return search(queryEmbedding, topK, null);
    }

    @Override
    public List<VectorDocument> search(float[] queryEmbedding, int topK, Map<String, Object> filter) {
        try {
            ensureTable();
            String table = properties.getPgTable();
            String vCol = properties.getPgVectorColumn();
            String mCol = properties.getPgMetadataColumn();

            StringBuilder sql = new StringBuilder();
            // distance 作为输出列并按其升序排列：一次绑定查询向量即可（ORDER BY 引用输出列别名）
            sql.append("SELECT id, content, ").append(vCol).append("::text AS v, ")
                    .append(mCol).append("::text AS m, (")
                    .append(vCol).append(" ").append(distanceOperator()).append(" ?::vector) AS d ");
            sql.append("FROM ").append(table).append(" ");
            sql.append("WHERE ").append(vCol).append(" IS NOT NULL ");

            if (filter != null && !filter.isEmpty()) {
                for (Map.Entry<String, Object> entry : filter.entrySet()) {
                    sql.append("AND ").append(mCol).append(" ->> ? = ? ");
                }
            }

            sql.append("ORDER BY d ASC ");
            sql.append("LIMIT ?");

            try (Connection conn = getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                int idx = 1;
                // 绑定顺序严格按 SQL 文本顺序：SELECT 中的距离参数 → WHERE 过滤参数 → LIMIT
                ps.setString(idx++, toPgVectorString(queryEmbedding));
                if (filter != null) {
                    for (Map.Entry<String, Object> entry : filter.entrySet()) {
                        ps.setString(idx++, entry.getKey());
                        ps.setString(idx++, entry.getValue().toString());
                    }
                }
                ps.setInt(idx++, topK);

                List<VectorDocument> results = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString("id");
                        String content = rs.getString("content");
                        String v = rs.getString("v");
                        String m = rs.getString("m");
                        Map<String, Object> metadata = new HashMap<>();
                        if (m != null && !m.isEmpty()) {
                            try {
                                metadata = objectMapper.readValue(m,
                                        new TypeReference<Map<String, Object>>() {});
                            } catch (Exception ignored) {}
                        }
                        VectorDocument document = new VectorDocument(id, content,
                                fromPgVectorString(v, queryEmbedding.length), metadata);
                        // 回填相似度得分：RAG 的 min-score 过滤与 MMR 重排依赖此字段
                        document.setSimilarityScore(toSimilarity(rs.getDouble("d")));
                        results.add(document);
                    }
                }
                return results;
            }
        } catch (Exception e) {
            log.error("[AI-VECTOR-PG] search failed: err={}", e.getMessage());
            throw new RuntimeException("PgVectorStore search failed", e);
        }
    }

    /**
     * 按 similarity 配置返回 pgvector 距离运算符：
     * cosine → {@code <=>}、dot → {@code <#>}（负内积）、其余（l2）→ {@code <->}。
     * 使排序与 {@code vector-store.similarity} 配置一致，而非固定使用 L2 距离。
     */
    String distanceOperator() {
        String similarity = properties.getSimilarity();
        if ("cosine".equalsIgnoreCase(similarity)) {
            return "<=>";
        }
        if ("dot".equalsIgnoreCase(similarity)) {
            return "<#>";
        }
        return "<->";
    }

    /**
     * 将 pgvector 距离换算为相似度得分（越大越相似），供 min-score 过滤与 MMR 重排使用：
     * cosine: {@code 1 - d}（d ∈ [0,2]）；dot: {@code -d}（pgvector 返回负内积）；l2: {@code 1/(1+d)}。
     */
    double toSimilarity(double distance) {
        String similarity = properties.getSimilarity();
        if ("cosine".equalsIgnoreCase(similarity)) {
            return 1.0D - distance;
        }
        if ("dot".equalsIgnoreCase(similarity)) {
            return -distance;
        }
        return 1.0D / (1.0D + distance);
    }

    @Override
    public boolean deleteById(String id) {
        try {
            String table = properties.getPgTable();
            String sql = "DELETE FROM " + table + " WHERE id = ?";
            try (Connection conn = getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        } catch (Exception e) {
            log.error("[AI-VECTOR-PG] deleteById failed: id={}, err={}", id, e.getMessage());
            return false;
        }
    }

    @Override
    public int deleteByIds(List<String> ids) {
        int count = 0;
        for (String id : ids) { if (deleteById(id)) count++; }
        return count;
    }

    @Override
    public int deleteByDocIdPrefix(String docIdPrefix) {
        if (!StringUtils.hasText(docIdPrefix)) {
            return 0;
        }
        try {
            // 块 ID 约定为 {docId}#{chunkIndex}，使用 LIKE 匹配前缀
            String table = properties.getPgTable();
            String sql = "DELETE FROM " + table + " WHERE id LIKE ?";
            try (Connection conn = getConnection();
                 PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, docIdPrefix + "%");
                return ps.executeUpdate();
            }
        } catch (Exception e) {
            log.error("[AI-VECTOR-PG] deleteByDocIdPrefix failed: prefix={}, err={}", docIdPrefix, e.getMessage());
            return 0;
        }
    }

    @Override
    public int size() {
        try {
            // 表名已在构造时 validatePgIdentifiers 校验（仅字母数字下划线），此处直接拼接安全
            String table = properties.getPgTable();
            try (Connection conn = getConnection();
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
                if (rs.next()) return rs.getInt(1);
            }
        } catch (Exception e) {
            log.error("[AI-VECTOR-PG] size failed: err={}", e.getMessage());
        }
        return 0;
    }

    @Override
    public void clear() {
        try {
            // 表名已在构造时 validatePgIdentifiers 校验，TRUNCATE 无用户输入参数
            String table = properties.getPgTable();
            try (Connection conn = getConnection();
                 Statement stmt = conn.createStatement()) {
                stmt.execute("TRUNCATE TABLE " + table);
            }
            log.info("[AI-VECTOR-PG] table truncated: {}", table);
        } catch (Exception e) {
            log.error("[AI-VECTOR-PG] clear failed: err={}", e.getMessage());
        }
    }
}
