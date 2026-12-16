package com.hify.provider.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 文本向量化响应。
 * vectors 与请求 texts 一一对应（已按 index 排序）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmbeddingResponse {

    /** 与请求 texts 顺序一一对应的向量 */
    private List<float[]> vectors;

    /** 本次调用消耗的输入 token 数，未知为 null */
    private Integer tokenUsage;

    public static EmbeddingResponse of(List<float[]> vectors, Integer tokenUsage) {
        return new EmbeddingResponse(vectors, tokenUsage);
    }

    public static EmbeddingResponse error(String message) {
        throw new RuntimeException(message);
    }
}
