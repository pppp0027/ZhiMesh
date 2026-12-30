package com.pppp.zhimesh.knowledge.document;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25IndexService;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.FileService;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Objects;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_EXIST;

/**
 * Owns knowledge-base document item CRUD, content-edit fencing/sync, catalog
 * queries, counts, and item-level three-tier privilege checks.
 *
 * <p>Item deletion and graph-cleanup retries live in
 * {@link KnowledgeBaseItemCleanupService}; legacy in-process async indexing and
 * timeout recovery live in {@link KnowledgeBaseLegacyIndexingService}.
 */
@Slf4j
@Service
public class KnowledgeBaseItemService extends ServiceImpl<KnowledgeBaseItemMapper, KnowledgeBaseItem> {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IKnowledgeEmbeddingService iKnowledgeEmbeddingService;

    @Resource
    private FileService fileService;

    @Resource
    private Bm25IndexService bm25IndexService;

    @Resource
    private KnowledgeBaseMapper knowledgeBaseMapper;

    @Resource
    private KnowledgeBaseAccessService knowledgeBaseAccessService;

    @Lazy
    @Resource
    private PersistentIndexTaskDispatcher persistentIndexTaskDispatcher;

    @Transactional
    public KnowledgeBaseItem saveOrUpdate(KbItemEditReq itemEditReq) {
        KnowledgeBaseItem previous = null;
        // Authorize before mutating: by knowledge-base uuid when creating (no item
        // uuid exists yet), by item id when updating (the client-controlled uuid
        // cannot be trusted; the real target is resolved by id).
        if (null == itemEditReq.getId() || itemEditReq.getId() < 1) {
            checkWritePrivilegeByKb(itemEditReq.getKbUuid());
        } else {
            checkWritePrivilegeById(itemEditReq.getId());
            previous = baseMapper.selectById(itemEditReq.getId());
            if (previous == null) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
        }
        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setTitle(itemEditReq.getTitle());
        if (StringUtils.isNotBlank(itemEditReq.getBrief())) {
            item.setBrief(itemEditReq.getBrief());
        } else {
            item.setBrief(StringUtils.substring(itemEditReq.getRemark(), 0, 200));
        }
        item.setRemark(itemEditReq.getRemark());
        if (null == itemEditReq.getId() || itemEditReq.getId() < 1) {
            item.setUuid(UuidUtil.createShort());
            item.setKbId(itemEditReq.getKbId());
            item.setKbUuid(itemEditReq.getKbUuid());
            baseMapper.insert(item);
        } else {
            item.setId(itemEditReq.getId());
            boolean contentChanged = !Objects.equals(previous.getRemark(), item.getRemark());
            if (contentChanged) {
                // Fence every in-flight derived-index build in the same row update.
                // A worker holding an older snapshot can no longer publish it as current.
                item.setActiveChunkSetUuid("");
                item.setEmbeddingChunkSetUuid("");
                item.setGraphicalChunkSetUuid("");
                item.setFulltextChunkSetUuid("");
                item.setEmbeddingStatus(EmbeddingStatusEnum.NONE);
                item.setEmbeddingStatusChangeTime(LocalDateTime.now());
                item.setEmbeddingStartedAt(null);
                item.setEmbeddingCompletedAt(null);
                item.setFulltextStatus(FulltextStatusEnum.NONE);
                item.setFulltextStatusChangeTime(LocalDateTime.now());
                item.setFulltextStartedAt(null);
                item.setFulltextCompletedAt(null);
            }
            baseMapper.updateById(item);
            if (contentChanged) {
                if (persistentIndexTaskDispatcher != null) {
                    persistentIndexTaskDispatcher.cancelActiveTasksForItem(
                            previous.getUuid(), "Item content updated");
                }
                // Drop stale lexical and vector entries together so hybrid retrieval stays consistent.
                bm25IndexService.deleteByItemUuid(previous.getUuid());
                iKnowledgeEmbeddingService.deleteByItemUuid(previous.getUuid());
            }
        }

        String changedKbUuid = previous == null ? item.getKbUuid() : previous.getKbUuid();
        stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, changedKbUuid);
        return baseMapper.selectById(item.getId());
    }

    public KnowledgeBaseItem getEnable(String uuid) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(KnowledgeBaseItem::getUuid, uuid)
                .one();
    }

    /** Search items in a knowledge base by keyword. */
    public Page<KbItemDto> search(String kbUuid, String keyword, Integer currentPage, Integer pageSize) {
        Page<KbItemDto> page = baseMapper.searchByKb(new Page<>(currentPage, pageSize), kbUuid, keyword);
        page.getRecords().forEach(item -> item.setSourceFileUrl(fileService.getUrl(item.getSourceFileUuid())));
        return page;
    }

    public int countByKbUuid(String kbUuid) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(KnowledgeBaseItem::getKbUuid, kbUuid)
                .count()
                .intValue();
    }

    public int countTodayCreated() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime beginTime = LocalDateTime.of(now.getYear(), now.getMonth(), now.getDayOfMonth(), 0, 0, 0);
        LocalDateTime endTime = beginTime.plusDays(1);
        return baseMapper.countCreatedByTimePeriod(beginTime, endTime);
    }

    public int countAllCreated() {
        return baseMapper.countAllCreated();
    }

    /** Fetch a knowledge-base item by uuid after a read-privilege check. */
    public KnowledgeBaseItem info(String uuid) {
        checkReadPrivilege(uuid);
        return getEnable(uuid);
    }

    /** Write-privilege check: allows the owner/team writer or an admin. Throws A_USER_NOT_AUTH on denial. */
    public void checkWritePrivilege(String uuid) {
        if (!hasWritePrivilege(uuid)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }

    /** Write-privilege probe without throwing, used by batch flows that skip unauthorized items. */
    public boolean hasWritePrivilege(String uuid) {
        if (StringUtils.isBlank(uuid)) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        if (Boolean.TRUE.equals(user.getIsAdmin())) {
            return true;
        }
        KnowledgeBase kb = loadOwningKbByItemUuid(uuid);
        return kb != null && knowledgeBaseAccessService.canWrite(user, kb);
    }

    /** Write-privilege check keyed by knowledge-base uuid for item creation. */
    public void checkWritePrivilegeByKb(String kbUuid) {
        if (!hasWritePrivilegeByKb(kbUuid)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }

    /** Write-privilege probe keyed by knowledge-base uuid. */
    public boolean hasWritePrivilegeByKb(String kbUuid) {
        if (StringUtils.isBlank(kbUuid)) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        if (Boolean.TRUE.equals(user.getIsAdmin())) {
            return true;
        }
        KnowledgeBase kb = ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getUuid, kbUuid)
                .one();
        return kb != null && knowledgeBaseAccessService.canWrite(user, kb);
    }

    /** Write-privilege check keyed by item id for item updates. */
    public void checkWritePrivilegeById(Long id) {
        if (!hasWritePrivilegeById(id)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }

    /** Write-privilege probe keyed by item id. */
    public boolean hasWritePrivilegeById(Long id) {
        if (null == id || id < 1) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        if (Boolean.TRUE.equals(user.getIsAdmin())) {
            return true;
        }
        KnowledgeBaseItem item = baseMapper.selectById(id);
        KnowledgeBase kb = item == null ? null : knowledgeBaseMapper.selectById(item.getKbId());
        return kb != null && knowledgeBaseAccessService.canWrite(user, kb);
    }

    /** Read-privilege check masking denials as A_DATA_NOT_FOUND to avoid leaking private KBs. */
    public void checkReadPrivilege(String uuid) {
        if (StringUtils.isBlank(uuid)) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        if (Boolean.TRUE.equals(user.getIsAdmin())) {
            return;
        }
        KnowledgeBase kb = loadOwningKbByItemUuid(uuid);
        if (kb == null || !knowledgeBaseAccessService.canRead(user, kb)) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
    }

    private KnowledgeBase loadOwningKbByItemUuid(String itemUuid) {
        KnowledgeBaseItem item = lambdaQuery()
                .eq(KnowledgeBaseItem::getUuid, itemUuid)
                .one();
        return item == null ? null : knowledgeBaseMapper.selectById(item.getKbId());
    }
}
