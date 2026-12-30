package com.pppp.zhimesh.knowledge.document;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * Recovers legacy non-leased item indexing statuses (embedding, graph,
 * fulltext) stuck in {@code DOING} beyond their configured timeout windows.
 */
@Slf4j
@Service
public class KnowledgeBaseItemRecoveryService {

    private final KnowledgeBaseItemMapper baseMapper;
    private final ZhiMeshProperties adiProperties;

    public KnowledgeBaseItemRecoveryService(KnowledgeBaseItemMapper baseMapper,
                                            ZhiMeshProperties adiProperties) {
        this.baseMapper = baseMapper;
        this.adiProperties = adiProperties;
    }

    public int failTimedOutGraphIndexing() {
        return failTimedOutGraphIndexing(LocalDateTime.now());
    }

    int failTimedOutGraphIndexing(LocalDateTime now) {
        long timeoutMinutes = Math.max(1L, adiProperties.getIndexing().getGraphDoingTimeoutMinutes());
        int recovered = failGraphIndexingStartedBefore(now, now.minusMinutes(timeoutMinutes));
        if (recovered > 0) {
            log.warn("Recovered {} item(s) from abandoned graph indexing, timeoutMinutes:{}",
                    recovered, timeoutMinutes);
        }
        return recovered;
    }

    public int failGraphIndexingStartedBefore(LocalDateTime staleBefore) {
        return failGraphIndexingStartedBefore(LocalDateTime.now(), staleBefore);
    }

    int failGraphIndexingStartedBefore(LocalDateTime now, LocalDateTime staleBefore) {
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = new LambdaUpdateWrapper<KnowledgeBaseItem>()
                .eq(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.DOING)
                .lt(KnowledgeBaseItem::getGraphicalStatusChangeTime, staleBefore)
                .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.FAIL)
                .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, now);
        return baseMapper.update(null, wrapper);
    }

    public int failTimedOutEmbeddingIndexing() {
        return failTimedOutEmbeddingIndexing(LocalDateTime.now());
    }

    int failTimedOutEmbeddingIndexing(LocalDateTime now) {
        long timeoutMinutes = Math.max(1L, adiProperties.getIndexing().getEmbeddingDoingTimeoutMinutes());
        LocalDateTime staleBefore = now.minusMinutes(timeoutMinutes);
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = new LambdaUpdateWrapper<KnowledgeBaseItem>()
                .eq(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.DOING)
                .lt(KnowledgeBaseItem::getEmbeddingStatusChangeTime, staleBefore)
                .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.FAIL)
                .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, now);
        int recovered = baseMapper.update(null, wrapper);
        if (recovered > 0) {
            log.warn("Recovered {} item(s) from abandoned embedding indexing, timeoutMinutes:{}",
                    recovered, timeoutMinutes);
        }
        return recovered;
    }

    public int failTimedOutFulltextIndexing() {
        return failTimedOutFulltextIndexing(LocalDateTime.now());
    }

    int failTimedOutFulltextIndexing(LocalDateTime now) {
        long timeoutMinutes = Math.max(1L, adiProperties.getIndexing().getFulltextDoingTimeoutMinutes());
        LocalDateTime staleBefore = now.minusMinutes(timeoutMinutes);
        LambdaUpdateWrapper<KnowledgeBaseItem> wrapper = new LambdaUpdateWrapper<KnowledgeBaseItem>()
                .eq(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.DOING)
                .lt(KnowledgeBaseItem::getFulltextStatusChangeTime, staleBefore)
                .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.FAIL)
                .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now);
        int recovered = baseMapper.update(null, wrapper);
        if (recovered > 0) {
            log.warn("Recovered {} item(s) from abandoned fulltext indexing, timeoutMinutes:{}",
                    recovered, timeoutMinutes);
        }
        return recovered;
    }
}
