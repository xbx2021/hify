package com.hify.knowledge.store;

import com.hify.knowledge.dto.ChunkVO;

import java.util.List;

/**
 * 分片存储抽象。
 * 生产实现为 pgvector（PgVectorChunkStore），未配置 PG 时降级为内存实现（InMemoryChunkStore）。
 */
public interface ChunkStore {

    /** 覆盖保存某文档的全部分片（先删后写，保证幂等） */
    void saveDocumentChunks(Long documentId, Long knowledgeBaseId, List<ChunkRecord> chunks);

    /** 删除某文档的全部分片 */
    void deleteByDocumentId(Long documentId);

    /** 删除某知识库的全部分片 */
    void deleteByKnowledgeBaseId(Long knowledgeBaseId);

    /** 取某文档的全部分片（按 chunk_index 升序） */
    List<ChunkVO> getByDocumentId(Long documentId);

    /** 相似度检索：按余弦距离升序取 topK */
    List<ChunkVO> search(Long knowledgeBaseId, float[] queryVector, int topK);
}
