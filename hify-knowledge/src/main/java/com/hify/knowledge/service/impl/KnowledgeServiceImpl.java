package com.hify.knowledge.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hify.common.dto.PageResult;
import com.hify.common.dto.Result;
import com.hify.common.exception.BizException;
import com.hify.common.exception.ErrorCode;
import com.hify.knowledge.dto.*;
import com.hify.knowledge.entity.Document;
import com.hify.knowledge.entity.KnowledgeBase;
import com.hify.knowledge.mapper.DocumentMapper;
import com.hify.knowledge.mapper.KnowledgeBaseMapper;
import com.hify.knowledge.service.KnowledgeService;
import com.hify.knowledge.store.ChunkRecord;
import com.hify.knowledge.store.ChunkStore;
import com.hify.knowledge.util.TextSplitter;
import com.hify.provider.adapter.ProviderAdapter;
import com.hify.provider.adapter.ProviderAdapterFactory;
import com.hify.provider.dto.EmbeddingRequest;
import com.hify.provider.dto.EmbeddingResponse;
import com.hify.provider.entity.ModelConfig;
import com.hify.provider.entity.Provider;
import com.hify.provider.mapper.ModelConfigMapper;
import com.hify.provider.mapper.ProviderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

@Slf4j
@Service
public class KnowledgeServiceImpl implements KnowledgeService {

    private final KnowledgeBaseMapper kbMapper;
    private final DocumentMapper documentMapper;
    private final Executor asyncExecutor;
    private final ChunkStore chunkStore;
    private final ProviderAdapterFactory adapterFactory;
    private final ModelConfigMapper modelConfigMapper;
    private final ProviderMapper providerMapper;

    /** 暂存原始文件内容，processDocument 后清除（进程内中转，重启丢失） */
    private static final ConcurrentHashMap<Long, String> DOC_RAW_TEXT = new ConcurrentHashMap<>();
    private static final List<String> ALLOWED_TYPES = Arrays.asList("txt", "md", "pdf");
    private static final long MAX_SIZE = 10 * 1024 * 1024L; // 10MB

    @Value("${hify.embedding.model-config-id}")
    private Long embeddingModelConfigId;

    @Value("${hify.embedding.dimensions:1024}")
    private int dimensions;

    @Value("${hify.embedding.chunk-tokens:500}")
    private int chunkTokens;

    @Value("${hify.embedding.chunk-overlap:80}")
    private int chunkOverlap;

    @Value("${hify.embedding.batch-size:10}")
    private int batchSize;

    public KnowledgeServiceImpl(KnowledgeBaseMapper kbMapper,
                                DocumentMapper documentMapper,
                                @Qualifier("asyncExecutor") Executor asyncExecutor,
                                ChunkStore chunkStore,
                                ProviderAdapterFactory adapterFactory,
                                ModelConfigMapper modelConfigMapper,
                                ProviderMapper providerMapper) {
        this.kbMapper = kbMapper;
        this.documentMapper = documentMapper;
        this.asyncExecutor = asyncExecutor;
        this.chunkStore = chunkStore;
        this.adapterFactory = adapterFactory;
        this.modelConfigMapper = modelConfigMapper;
        this.providerMapper = providerMapper;
    }

    // ── 知识库 CRUD ───────────────────────────────────────────

    @Override
    public KnowledgeBaseVO createKb(KnowledgeBaseCreateRequest req) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setName(req.getName());
        kb.setDescription(req.getDescription() != null ? req.getDescription() : "");
        kb.setEnabled(1);
        kbMapper.insert(kb);
        return KnowledgeBaseVO.from(kb);
    }

    @Override
    public Result<PageResult<KnowledgeBaseVO>> listKb(int page, int pageSize, String name) {
        LambdaQueryWrapper<KnowledgeBase> wrapper = new LambdaQueryWrapper<KnowledgeBase>()
            .like(name != null && !name.isBlank(), KnowledgeBase::getName, name)
            .orderByDesc(KnowledgeBase::getCreatedAt);
        int size = Math.min(pageSize, 100);
        var p = kbMapper.selectPage(new Page<>(page, size), wrapper);
        List<KnowledgeBaseVO> list = p.getRecords().stream()
            .map(KnowledgeBaseVO::from).collect(Collectors.toList());
        return PageResult.of(list, p.getTotal(), (int) p.getCurrent(), (int) p.getSize());
    }

    @Override
    public KnowledgeBaseVO getKb(Long id) {
        return KnowledgeBaseVO.from(getKbOrThrow(id));
    }

    @Override
    public KnowledgeBaseVO updateKb(Long id, KnowledgeBaseUpdateRequest req) {
        KnowledgeBase kb = getKbOrThrow(id);
        if (req.getName() != null) kb.setName(req.getName());
        if (req.getDescription() != null) kb.setDescription(req.getDescription());
        if (req.getEnabled() != null) kb.setEnabled(req.getEnabled());
        kbMapper.updateById(kb);
        return KnowledgeBaseVO.from(kb);
    }

    @Override
    @Transactional
    public void deleteKb(Long id) {
        getKbOrThrow(id);
        // 逻辑删除下属文档，并清理向量库分片
        List<Document> docs = documentMapper.selectList(
            new LambdaQueryWrapper<Document>().eq(Document::getKnowledgeBaseId, id));
        for (Document doc : docs) {
            chunkStore.deleteByDocumentId(doc.getId());
            documentMapper.deleteById(doc.getId());
        }
        chunkStore.deleteByKnowledgeBaseId(id);
        kbMapper.deleteById(id);
    }

    // ── 文档 CRUD ─────────────────────────────────────────────

    @Override
    public DocumentVO uploadDocument(Long kbId, MultipartFile file) {
        getKbOrThrow(kbId);

        // 校验文件类型
        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "file";
        String ext = originalName.contains(".")
            ? originalName.substring(originalName.lastIndexOf('.') + 1).toLowerCase()
            : "";
        if (!ALLOWED_TYPES.contains(ext)) {
            throw new BizException(ErrorCode.PARAM_ERROR);
        }
        if (file.getSize() > MAX_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR);
        }

        // 读取文件内容（txt/md 直接读文本，pdf 降级为文件名占位）
        String rawText = "";
        try {
            if ("txt".equals(ext) || "md".equals(ext)) {
                rawText = new String(file.getBytes(), java.nio.charset.StandardCharsets.UTF_8);
            } else {
                rawText = "[PDF 文件：" + originalName + "，暂未解析 PDF 内容]";
            }
        } catch (IOException e) {
            log.warn("读取文件内容失败: {}", e.getMessage());
        }
        final String rawTextFinal = rawText;

        // 写 document 记录
        Document doc = new Document();
        doc.setKnowledgeBaseId(kbId);
        doc.setName(originalName);
        doc.setFileType(ext);
        doc.setFileSize(file.getSize());
        doc.setStatus("PENDING");
        doc.setErrorMessage("");
        doc.setChunkCount(0);
        documentMapper.insert(doc);

        Long docId = doc.getId();
        if (!rawTextFinal.isBlank()) {
            DOC_RAW_TEXT.put(docId, rawTextFinal);
        }
        asyncExecutor.execute(() -> processDocument(docId));

        return DocumentVO.from(doc);
    }

    @Override
    public Result<PageResult<DocumentVO>> listDocuments(Long kbId, int page, int pageSize) {
        getKbOrThrow(kbId);
        LambdaQueryWrapper<Document> wrapper = new LambdaQueryWrapper<Document>()
            .eq(Document::getKnowledgeBaseId, kbId)
            .orderByDesc(Document::getCreatedAt);
        int size = Math.min(pageSize, 100);
        var p = documentMapper.selectPage(new Page<>(page, size), wrapper);
        List<DocumentVO> list = p.getRecords().stream()
            .map(DocumentVO::from).collect(Collectors.toList());
        return PageResult.of(list, p.getTotal(), (int) p.getCurrent(), (int) p.getSize());
    }

    @Override
    public DocumentVO getDocument(Long id) {
        Document doc = documentMapper.selectById(id);
        if (doc == null) throw new BizException(ErrorCode.DOCUMENT_NOT_FOUND);
        return DocumentVO.from(doc);
    }

    @Override
    public List<ChunkVO> getChunks(Long documentId) {
        Document doc = documentMapper.selectById(documentId);
        if (doc == null) throw new BizException(ErrorCode.DOCUMENT_NOT_FOUND);
        return chunkStore.getByDocumentId(documentId);
    }

    @Override
    @Transactional
    public void deleteDocument(Long id) {
        Document doc = documentMapper.selectById(id);
        if (doc == null) throw new BizException(ErrorCode.DOCUMENT_NOT_FOUND);
        chunkStore.deleteByDocumentId(id);
        documentMapper.deleteById(id);
    }

    // ── RAG 检索 ──────────────────────────────────────────────

    @Override
    public List<ChunkVO> searchChunks(Long knowledgeBaseId, String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        float[] queryVector = embedTexts(List.of(query)).get(0);
        List<ChunkVO> result = chunkStore.search(knowledgeBaseId, queryVector, topK);
        log.info("RAG 检索 kbId={} query='{}' 命中 {}/{} 条",
                knowledgeBaseId, query, result.size(), topK);
        return result;
    }

    // ── 管线处理 ─────────────────────────────────────────────

    private void processDocument(Long documentId) {
        Document doc = documentMapper.selectById(documentId);
        if (doc == null) return;
        try {
            doc.setStatus("PROCESSING");
            documentMapper.updateById(doc);

            String rawText = DOC_RAW_TEXT.remove(documentId);
            List<String> texts = TextSplitter.split(
                    rawText == null ? "" : rawText, chunkTokens, chunkOverlap);
            if (texts.isEmpty()) {
                texts = List.of(String.format("【%s】（文档内容未能解析）", doc.getName()));
            }

            List<float[]> vectors = embedTexts(texts);
            String modelId = resolveEmbeddingModel().getModelId();

            List<ChunkRecord> chunks = new ArrayList<>();
            for (int i = 0; i < texts.size(); i++) {
                chunks.add(ChunkRecord.builder()
                        .documentId(documentId)
                        .knowledgeBaseId(doc.getKnowledgeBaseId())
                        .chunkIndex(i)
                        .content(texts.get(i))
                        .tokenCount(TextSplitter.estimateTokens(texts.get(i)))
                        .embedding(vectors.get(i))
                        .model(modelId)
                        .build());
            }
            chunkStore.saveDocumentChunks(documentId, doc.getKnowledgeBaseId(), chunks);

            doc.setChunkCount(chunks.size());
            doc.setStatus("DONE");
            doc.setErrorMessage("");
            documentMapper.updateById(doc);
            log.info("文档处理完成 docId={}, chunks={}", documentId, chunks.size());
        } catch (Exception e) {
            log.error("文档处理失败 docId={}", documentId, e);
            doc.setStatus("FAILED");
            doc.setErrorMessage(e.getMessage() != null ? e.getMessage() : "处理失败");
            documentMapper.updateById(doc);
        }
    }

    /** 批量向量化，按 batch-size 分批调用，结果与输入顺序一致 */
    private List<float[]> embedTexts(List<String> texts) {
        EmbeddingModel model = resolveEmbeddingModel();
        List<float[]> all = new ArrayList<>();
        int size = Math.max(1, batchSize);
        for (int from = 0; from < texts.size(); from += size) {
            int to = Math.min(from + size, texts.size());
            List<String> batch = texts.subList(from, to);
            EmbeddingRequest req = EmbeddingRequest.builder()
                    .modelId(model.getModelId())
                    .texts(batch)
                    .dimensions(dimensions)
                    .build();
            EmbeddingResponse resp = model.getAdapter().embed(model.getProvider(), req);
            if (resp == null || resp.getVectors() == null || resp.getVectors().size() != batch.size()) {
                throw new IllegalStateException("向量化返回的向量数量与输入不一致");
            }
            all.addAll(resp.getVectors());
        }
        return all;
    }

    /** 解析 embedding 模型配置：model-config-id → ModelConfig → Provider → Adapter */
    private EmbeddingModel resolveEmbeddingModel() {
        if (embeddingModelConfigId == null || embeddingModelConfigId <= 0) {
            throw new IllegalStateException("未配置 hify.embedding.model-config-id");
        }
        ModelConfig mc = modelConfigMapper.selectById(embeddingModelConfigId);
        if (mc == null || mc.getEnabled() != 1) {
            throw new IllegalStateException("embedding 模型配置不存在或已禁用: " + embeddingModelConfigId);
        }
        Provider provider = providerMapper.selectById(mc.getProviderId());
        if (provider == null || provider.getEnabled() != 1) {
            throw new IllegalStateException("embedding 模型提供商不存在或已禁用");
        }
        return new EmbeddingModel(provider, mc.getModelId(), adapterFactory.get(provider.getType()));
    }

    private KnowledgeBase getKbOrThrow(Long id) {
        KnowledgeBase kb = kbMapper.selectById(id);
        if (kb == null) throw new BizException(ErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        return kb;
    }

    /** embedding 模型解析结果 */
    private static class EmbeddingModel {
        private final Provider provider;
        private final String modelId;
        private final ProviderAdapter adapter;

        EmbeddingModel(Provider provider, String modelId, ProviderAdapter adapter) {
            this.provider = provider;
            this.modelId = modelId;
            this.adapter = adapter;
        }

        Provider getProvider() { return provider; }
        String getModelId() { return modelId; }
        ProviderAdapter getAdapter() { return adapter; }
    }
}
