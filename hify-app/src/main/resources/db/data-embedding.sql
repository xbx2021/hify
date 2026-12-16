-- ============================================================
-- Embedding 模型配置初始化（在 MySQL 主库执行）
-- 阿里百炼 OpenAI 兼容模式：text-embedding-v4，1024 维。
-- 【重要】auth_config 的 key 必须是 api_key（下划线），与 OpenAiAdapter.getAuth 一致。
-- 执行后把下方 model_config 的 id 填入配置：hify.embedding.model-config-id
-- ============================================================

-- 供应商：base_url 带 /v1，适配 OpenAiAdapter.embeddingUrl 的两种写法
INSERT INTO provider(name, type, base_url, auth_config, description, enabled, deleted, created_at, updated_at)
VALUES (
    'aliyun-bailian-embedding',
    'OPENAI_COMPATIBLE',
    'https://dashscope.aliyuncs.com/compatible-mode/v1',
    '{"api_key": "sk-ws-H.XEHMMEL.Kumo.MEUCIQD-FVO82jCuW8IrcjzeBSqC8ayEkzh6TS5kJX2dBvhWvwIgQID0aUYcQXMhgyGT-pdlGOP_QYLNbwbG5siAvkLRC3g"}',  -- 后续替换为真实 api_key
    '阿里百炼 text-embedding-v4 向量化专用',
    1, 0, NOW(), NOW()
);

-- 模型配置：dimensions 固定 1024，与 pgvector vector(1024) 一致
INSERT INTO model_config(provider_id, name, model_id, context_size, extra_params, enabled, deleted, created_at, updated_at)
SELECT
    p.id,
    '百炼 text-embedding-v4',
    'text-embedding-v4',
    8192,
    '{"dimensions": 1024, "purpose": "embedding"}',
    1, 0, NOW(), NOW()
FROM provider p
WHERE p.name = 'aliyun-bailian-embedding' AND p.deleted = 0;

-- 查询生成的 model_config id，填到 application.yml 的 hify.embedding.model-config-id
SELECT id AS embedding_model_config_id FROM model_config
WHERE name = '百炼 text-embedding-v4' AND deleted = 0;
