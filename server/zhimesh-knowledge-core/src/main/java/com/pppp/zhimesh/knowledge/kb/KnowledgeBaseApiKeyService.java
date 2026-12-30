package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.kernel.exception.BaseException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_API_KEY_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;

/**
 * Owns KB-level external API key rotation, validation, and key-state reads
 * with row-level locking on rotation and MANAGE authorization checks.
 */
@Service
public class KnowledgeBaseApiKeyService {

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseAuthorizationService authorizationService;

    public KnowledgeBaseApiKeyService(KnowledgeBaseMapper knowledgeBaseMapper,
                                      KnowledgeBaseAuthorizationService authorizationService) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.authorizationService = authorizationService;
    }

    @Transactional
    public void rotateKey(String kbUuid, String encryptedKey) {
        if (encryptedKey == null || encryptedKey.isBlank()) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        KnowledgeBase kb = ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getUuid, kbUuid)
                .last("FOR UPDATE")
                .oneOpt()
                .orElseThrow(() -> new BaseException(A_DATA_NOT_FOUND));
        if (!authorizationService.canManageCurrentUser(kb)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
        if (!ChainWrappers.lambdaUpdateChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getId, kb.getId())
                .set(KnowledgeBase::getApiKey, encryptedKey)
                .update()) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
    }

    public KnowledgeWritePort.KeyOwner validateKey(String encryptedKey) {
        if (encryptedKey == null || encryptedKey.isBlank()) {
            throw new BaseException(A_API_KEY_NOT_FOUND);
        }
        KnowledgeBase kb = ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .select(KnowledgeBase::getUuid, KnowledgeBase::getOwnerId)
                .eq(KnowledgeBase::getApiKey, encryptedKey)
                .oneOpt()
                .orElseThrow(() -> new BaseException(A_API_KEY_NOT_FOUND));
        return new KnowledgeWritePort.KeyOwner(kb.getUuid(), kb.getOwnerId());
    }

    public KnowledgeWritePort.KeyState keyState(String kbUuid, boolean requireManage) {
        KnowledgeBase kb = authorizationService.getOrThrow(kbUuid);
        boolean allowed = authorizationService.canManageCurrentUser(kb);
        if (requireManage && !allowed) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
        return new KnowledgeWritePort.KeyState(kb.getApiKey(), allowed);
    }
}
