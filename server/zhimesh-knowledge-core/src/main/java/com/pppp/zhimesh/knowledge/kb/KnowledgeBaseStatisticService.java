package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.platform.entity.User;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;

/**
 * Manages knowledge-base star toggles and atomic statistics recalculation
 * signals drained from Redis via {@code SPOP} (S6 L2).
 */
@Slf4j
@Service
public class KnowledgeBaseStatisticService {

    static final int MAX_SIGNALS_PER_TICK = 1000;

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseAuthorizationService authorizationService;
    private final KnowledgeBaseStarService knowledgeBaseStarRecordService;
    private final IKnowledgeEmbeddingService embeddingService;
    private final StringRedisTemplate stringRedisTemplate;

    public KnowledgeBaseStatisticService(KnowledgeBaseMapper knowledgeBaseMapper,
                                         KnowledgeBaseAuthorizationService authorizationService,
                                         KnowledgeBaseStarService knowledgeBaseStarRecordService,
                                         IKnowledgeEmbeddingService embeddingService,
                                         StringRedisTemplate stringRedisTemplate) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.authorizationService = authorizationService;
        this.knowledgeBaseStarRecordService = knowledgeBaseStarRecordService;
        this.embeddingService = embeddingService;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    /**
     * Star or unstar a knowledge base.
     *
     * @return {@code true} when starred; {@code false} when unstarred
     */
    @Transactional
    public boolean toggleStar(User user, String kbUuid) {
        KnowledgeBase knowledgeBase = authorizationService.getOrThrow(kbUuid);
        boolean star;
        KnowledgeBaseStar oldRecord = knowledgeBaseStarRecordService.getRecord(user.getId(), kbUuid);
        if (null == oldRecord) {
            KnowledgeBaseStar starRecord = new KnowledgeBaseStar();
            starRecord.setUserId(user.getId());
            starRecord.setUserUuid(user.getUuid());
            starRecord.setKbId(knowledgeBase.getId());
            starRecord.setKbUuid(kbUuid);
            knowledgeBaseStarRecordService.save(starRecord);
            star = true;
        } else {
            knowledgeBaseStarRecordService.removeById(oldRecord.getId());
            star = false;
        }
        int starCount = star ? knowledgeBase.getStarCount() + 1 : knowledgeBase.getStarCount() - 1;
        ChainWrappers.lambdaUpdateChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getId, knowledgeBase.getId())
                .set(KnowledgeBase::getStarCount, starCount)
                .update();
        return star;
    }

    /** Adds or removes a star without allowing the user workspace to touch a system KB. */
    @Transactional
    public boolean toggleStarForUserWorkspace(User user, String kbUuid) {
        authorizationService.checkReadPrivilege(kbUuid);
        return toggleStar(user, kbUuid);
    }

    /** Enqueues a knowledge-base uuid for deferred statistics recalculation. */
    public void updateStatistic(String kbUuid) {
        stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, kbUuid);
    }

    /**
     * Atomically claims pending statistics recalculation signals via Redis
     * {@code SPOP}, recalculating each knowledge base once without dropping
     * concurrent signals written mid-recalculation (S6 L2). Failed entries are
     * requeued after the tick finishes so transient errors retry next cycle.
     */
    public void updateStatistic() {
        try {
            SetOperations<String, String> setOps = stringRedisTemplate.opsForSet();
            Set<String> failed = new LinkedHashSet<>();
            for (int i = 0; i < MAX_SIGNALS_PER_TICK; i++) {
                String kbUuid = setOps.pop(KB_STATISTIC_RECALCULATE_SIGNAL);
                if (kbUuid == null) {
                    break;
                }
                if (StringUtils.isBlank(kbUuid)) {
                    continue;
                }
                try {
                    int embeddingCount = embeddingService.countByKbUuid(kbUuid);
                    knowledgeBaseMapper.updateStatByUuid(kbUuid, embeddingCount);
                } catch (Exception e) {
                    log.error("Failed to update knowledge base statistics, kbUuid:{}", kbUuid, e);
                    failed.add(kbUuid);
                }
            }
            if (!failed.isEmpty()) {
                try {
                    setOps.add(KB_STATISTIC_RECALCULATE_SIGNAL, failed.toArray(String[]::new));
                } catch (Exception requeueException) {
                    log.error("Failed to requeue knowledge base statistics signals, kbUuids:{}",
                            failed, requeueException);
                }
            }
        } catch (Exception e) {
            log.error("updateStatistic execution exception", e);
        }
    }
}
