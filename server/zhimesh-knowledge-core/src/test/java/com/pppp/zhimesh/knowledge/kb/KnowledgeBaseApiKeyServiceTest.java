package com.pppp.zhimesh.knowledge.kb;

import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.service.MybatisTableInfoTestSupport;
import com.pppp.zhimesh.platform.service.SpringMessageSourceStub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_API_KEY_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeBaseApiKeyServiceTest {

    private KnowledgeBaseMapper knowledgeBaseMapper;
    private KnowledgeBaseAuthorizationService authorizationService;
    private KnowledgeBaseApiKeyService service;
    private SpringMessageSourceStub messageSourceStub;

    @BeforeAll
    static void initTableInfo() {
        MybatisTableInfoTestSupport.init(KnowledgeBase.class);
    }

    @BeforeEach
    void setUp() {
        knowledgeBaseMapper = mock(KnowledgeBaseMapper.class);
        authorizationService = mock(KnowledgeBaseAuthorizationService.class);
        service = new KnowledgeBaseApiKeyService(knowledgeBaseMapper, authorizationService);
        messageSourceStub = SpringMessageSourceStub.install();
    }

    @AfterEach
    void tearDown() {
        messageSourceStub.close();
    }

    @Test
    void rotateKeyRejectsBlankKeyAndUnauthorizedCallerThenUpdates() {
        assertThatThrownBy(() -> service.rotateKey("kb-1", " "))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_PARAMS_ERROR.getCode());

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setUuid("kb-1");
        when(knowledgeBaseMapper.selectOne(any())).thenReturn(kb);
        when(authorizationService.canManageCurrentUser(kb)).thenReturn(false);

        assertThatThrownBy(() -> service.rotateKey("kb-1", "enc-key"))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_USER_NOT_AUTH.getCode());
        verify(knowledgeBaseMapper, never()).update(any(), any());

        when(authorizationService.canManageCurrentUser(kb)).thenReturn(true);
        when(knowledgeBaseMapper.update(any(), any())).thenReturn(1);
        service.rotateKey("kb-1", "enc-key");
        verify(knowledgeBaseMapper).update(any(), any());
    }

    @Test
    void validateKeyAndKeyStateEnforceLookupAndManageRequirement() {
        assertThatThrownBy(() -> service.validateKey(" "))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_API_KEY_NOT_FOUND.getCode());

        KnowledgeBase kb = new KnowledgeBase();
        kb.setUuid("kb-1");
        kb.setOwnerId(77L);
        kb.setApiKey("enc-secret");
        when(knowledgeBaseMapper.selectOne(any())).thenReturn(kb);

        KnowledgeWritePort.KeyOwner owner = service.validateKey("enc-secret");
        assertThat(owner.kbUuid()).isEqualTo("kb-1");
        assertThat(owner.ownerId()).isEqualTo(77L);

        when(authorizationService.getOrThrow("kb-1")).thenReturn(kb);
        when(authorizationService.canManageCurrentUser(kb)).thenReturn(false);
        assertThat(service.keyState("kb-1", false)).isEqualTo(new KnowledgeWritePort.KeyState("enc-secret", false));
        assertThatThrownBy(() -> service.keyState("kb-1", true))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_USER_NOT_AUTH.getCode());
    }
}
