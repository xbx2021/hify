package com.hify.provider.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 文本向量化请求。
 * 兼容 OpenAI /embeddings 接口格式。
 */
@Data
@Builder
public class EmbeddingRequest {

    /** 调用 API 时使用的模型标识（来自 model_config.model_id） */
    private String modelId;

    /** 待向量化的文本列表，单次条数受供应商限制（百炼 text-embedding-v4 单次 ≤10 条） */
    private List<String> texts;

    /** 输出向量维度，null 表示用模型默认值 */
    private Integer dimensions;
}
