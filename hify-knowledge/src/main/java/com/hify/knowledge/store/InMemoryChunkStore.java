package com.hify.knowledge.store;

import com.hify.knowledge.dto.ChunkVO;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 内存实现：仅在未配置 pgvector（如 mock profile）时启用，保证链路可跑。
 * 数据随进程重启丢失，不可用于生产。
 */
@Repository
@Conditional(VectorStoreCondition.OnMemory.class)
public class InMemoryChunkStore implements ChunkStore {

    private final Map<Long, List<ChunkRecord>> store = new ConcurrentHashMap<>();

    @Override
    public void saveDocumentChunks(Long documentId, Long knowledgeBaseId, List<ChunkRecord> chunks) {
        store.put(documentId, chunks == null ? List.of() : new ArrayList<>(chunks));
    }

    @Override
    public void deleteByDocumentId(Long documentId) {
        store.remove(documentId);
    }

    @Override
    public void deleteByKnowledgeBaseId(Long knowledgeBaseId) {
        store.entrySet().removeIf(e ->
                e.getValue().stream().anyMatch(c -> knowledgeBaseId.equals(c.getKnowledgeBaseId())));
    }

    @Override
    public List<ChunkVO> getByDocumentId(Long documentId) {
        return store.getOrDefault(documentId, List.of()).stream()
                .sorted(Comparator.comparingInt(ChunkRecord::getChunkIndex))
                .map(this::toVO)
                .collect(Collectors.toList());
    }

    @Override
    public List<ChunkVO> search(Long knowledgeBaseId, float[] queryVector, int topK) {
        return store.values().stream()
                .flatMap(List::stream)
                .filter(c -> knowledgeBaseId.equals(c.getKnowledgeBaseId()))
                .sorted((a, b) -> Double.compare(cosine(queryVector, b.getEmbedding()),
                        cosine(queryVector, a.getEmbedding())))
                .limit(topK)
                .map(this::toVO)
                .collect(Collectors.toList());
    }

    private ChunkVO toVO(ChunkRecord c) {
        ChunkVO vo = new ChunkVO();
        vo.setId(c.getDocumentId() * 10000L + c.getChunkIndex());
        vo.setDocumentId(c.getDocumentId());
        vo.setChunkIndex(c.getChunkIndex());
        vo.setContent(c.getContent());
        vo.setTokenCount(c.getTokenCount());
        return vo;
    }

    private static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) return 0;
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return (na == 0 || nb == 0) ? 0 : dot / Math.sqrt(na * nb);
    }
}
