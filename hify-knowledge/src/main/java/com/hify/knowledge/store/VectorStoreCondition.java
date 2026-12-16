package com.hify.knowledge.store;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 依据 spring.pgvector.host 是否配置，决定用 pgvector 还是内存版分片存储。
 */
public class VectorStoreCondition {

    /** host 非空 → 启用 pgvector */
    public static class OnPgVector implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String host = context.getEnvironment().getProperty("spring.pgvector.host");
            return host != null && !host.isBlank();
        }
    }

    /** host 为空/未配置 → 降级内存实现 */
    public static class OnMemory implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String host = context.getEnvironment().getProperty("spring.pgvector.host");
            return host == null || host.isBlank();
        }
    }
}
