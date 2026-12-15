-- mock profile 测试数据，仅用于本地开发验证

INSERT INTO provider(name, type, base_url, auth_config, description, enabled, deleted, created_at, updated_at)
VALUES ('OpenAI', 'OPENAI', 'https://api.openai.com', '{"apiKey":"sk-test"}', '', 1, 0, NOW(), NOW());

INSERT INTO model_config(provider_id, name, model_id, context_size, enabled, deleted, created_at, updated_at)
VALUES (1, 'GPT-4o', 'gpt-4o', 128000, 1, 0, NOW(), NOW());

INSERT INTO agent(name, description, model_config_id, system_prompt, temperature, max_tokens, deleted, created_at, updated_at)
VALUES ('Test Agent', 'mock测试用Agent', 1, 'You are a helpful assistant.', 0.7, 2048, 0, NOW(), NOW());

-- deepseek

INSERT INTO provider(name, type, base_url, auth_config, description, enabled, deleted, created_at, updated_at)
VALUES ('DeepSeek', 'OPENAI', 'https://api.deepseek.com', '{"apiKey":"c5a37e4d-e5bd-4be1-a635-2b58f33cf7e8"}', '', 1, 0, NOW(), NOW());

INSERT INTO model_config(provider_id, name, model_id, context_size, enabled, deleted, created_at, updated_at)
VALUES (2, 'deepseek-flash', 'deepseek-flash', 128000, 1, 0, NOW(), NOW());

INSERT INTO agent(name, description, model_config_id, system_prompt, temperature, max_tokens, deleted, created_at, updated_at)
VALUES ('Test Agent deepseek', 'mock测试用Agent-deepseek', 2, 'You are a helpful assistant.', 0.7, 2048, 0, NOW(), NOW());
