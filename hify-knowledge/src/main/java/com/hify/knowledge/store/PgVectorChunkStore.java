package com.hify.knowledge.store;

import com.hify.knowledge.dto.ChunkVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/**
 * pgvector 实现：分片正文与向量同存 PostgreSQL 的 document_chunk 表。
 * 向量以 "[0.1,0.2,...]" 字符串写入，用 ?::vector cast，避免依赖 JDBC 类型注册。
 */
@Slf4j
@Repository
@Conditional(VectorStoreCondition.OnPgVector.class)
public class PgVectorChunkStore implements ChunkStore {

    private final JdbcTemplate pgJdbcTemplate;

    public PgVectorChunkStore(@Qualifier("pgJdbcTemplate") JdbcTemplate pgJdbcTemplate) {
        this.pgJdbcTemplate = pgJdbcTemplate;
    }

    @Override
    public void saveDocumentChunks(Long documentId, Long knowledgeBaseId, List<ChunkRecord> chunks) {
        pgJdbcTemplate.update("DELETE FROM document_chunk WHERE document_id = ?", documentId);
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        String sql = "INSERT INTO document_chunk " +
                "(document_id, knowledge_base_id, chunk_index, content, token_count, model, embedding) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?::vector)";
        pgJdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                ChunkRecord c = chunks.get(i);
                ps.setLong(1, documentId);
                ps.setLong(2, knowledgeBaseId);
                ps.setInt(3, c.getChunkIndex());
                ps.setString(4, c.getContent());
                ps.setObject(5, c.getTokenCount());
                ps.setString(6, c.getModel());
                ps.setString(7, toVectorLiteral(c.getEmbedding()));
            }

            @Override
            public int getBatchSize() {
                return chunks.size();
            }
        });
    }

    @Override
    public void deleteByDocumentId(Long documentId) {
        pgJdbcTemplate.update("DELETE FROM document_chunk WHERE document_id = ?", documentId);
    }

    @Override
    public void deleteByKnowledgeBaseId(Long knowledgeBaseId) {
        pgJdbcTemplate.update("DELETE FROM document_chunk WHERE knowledge_base_id = ?", knowledgeBaseId);
    }

    @Override
    public List<ChunkVO> getByDocumentId(Long documentId) {
        String sql = "SELECT id, document_id, chunk_index, content, token_count " +
                "FROM document_chunk WHERE document_id = ? ORDER BY chunk_index ASC";
        return pgJdbcTemplate.query(sql, (rs, rowNum) -> {
            ChunkVO vo = new ChunkVO();
            vo.setId(rs.getLong("id"));
            vo.setDocumentId(rs.getLong("document_id"));
            vo.setChunkIndex(rs.getInt("chunk_index"));
            vo.setContent(rs.getString("content"));
            vo.setTokenCount(rs.getObject("token_count", Integer.class));
            return vo;
        }, documentId);
    }

    @Override
    public List<ChunkVO> search(Long knowledgeBaseId, float[] queryVector, int topK) {
        String vec = toVectorLiteral(queryVector);
        String sql = "SELECT id, document_id, chunk_index, content, token_count " +
                "FROM document_chunk WHERE knowledge_base_id = ? " +
                "ORDER BY embedding <=> ?::vector LIMIT ?";
        List<ChunkVO> result = pgJdbcTemplate.query(sql, (rs, rowNum) -> {
            ChunkVO vo = new ChunkVO();
            vo.setId(rs.getLong("id"));
            vo.setDocumentId(rs.getLong("document_id"));
            vo.setChunkIndex(rs.getInt("chunk_index"));
            vo.setContent(rs.getString("content"));
            vo.setTokenCount(rs.getObject("token_count", Integer.class));
            return vo;
        }, knowledgeBaseId, vec, topK);
        log.info("pgvector 检索 kbId={} topK={} 命中 {} 条", knowledgeBaseId, topK, result.size());
        return result;
    }

    /** float[] → pgvector 文本字面量 "[0.1,0.2,0.3]" */
    public static String toVectorLiteral(float[] vector) {
        if (vector == null || vector.length == 0) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(vector.length * 8);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }
}
