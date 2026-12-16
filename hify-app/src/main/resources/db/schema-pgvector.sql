-- ============================================================
-- pgvector 建表脚本（在 PostgreSQL 中执行，非 MySQL）
-- 执行前确认已安装 vector 扩展所需的权限；HNSW 全精度索引上限 2000 维，
-- 这里固定 1024 维，与 hify.embedding.dimensions 保持一致。
-- ============================================================

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS document_chunk (
    id               BIGSERIAL PRIMARY KEY,
    document_id      BIGINT       NOT NULL,
    knowledge_base_id BIGINT      NOT NULL,
    chunk_index      INT          NOT NULL,
    content          TEXT         NOT NULL,
    token_count      INT,
    model            VARCHAR(100),
    embedding        vector(1024) NOT NULL,
    created_at       TIMESTAMPTZ  DEFAULT now()
);

-- 按文档取分片 / 按知识库清理
CREATE INDEX IF NOT EXISTS idx_doc_chunk_doc ON document_chunk (document_id);
CREATE INDEX IF NOT EXISTS idx_doc_chunk_kb  ON document_chunk (knowledge_base_id);

-- 相似度检索索引：余弦距离，opclass 必须与查询运算符 <=> 一致
CREATE INDEX IF NOT EXISTS idx_doc_chunk_embedding
    ON document_chunk USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- 查询前可调大召回（默认 40）：
-- SET hnsw.ef_search = 100;
