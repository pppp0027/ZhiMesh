package com.pppp.zhimesh.common.knowledge.service;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaAskService;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RagEvaluationAskReq;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RagEvaluationAskResp;
import com.pppp.zhimesh.contract.knowledge.dto.RagEvaluationCandidateResp;
import com.pppp.zhimesh.contract.knowledge.dto.RagEvaluationRouteResp;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RetrievalMode;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * S2-03d unit tests for admin retrieval evaluation via KnowledgeRetrievalPort:
 * verifies admin-only permission enforcement, evaluation strategy/hit detail mapping,
 * and timeout/failure propagation.
 */
class KnowledgeBaseServiceEvaluationPortTest {

    private ApplicationContext previousContext;
    private KnowledgeBaseQaAskService service;
    private KnowledgeRetrievalPort retrievalPort;
    private AiModelService aiModelService;
    private UserDayCostService userDayCostService;

    private User adminUser;
    private User normalUser;
    private KnowledgeBase kb;
    private AiModel answerModel;

    @BeforeEach
    void setUp() {
        ApplicationContext context = mock(ApplicationContext.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(), any(), any())).thenReturn("Unauthorized");
        when(context.getBean(MessageSource.class)).thenReturn(messageSource);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);

        service = spy(new KnowledgeBaseQaAskService());
        retrievalPort = mock(KnowledgeRetrievalPort.class);
        aiModelService = mock(AiModelService.class);
        userDayCostService = mock(UserDayCostService.class);
        ReflectionTestUtils.setField(service, "knowledgeRetrievalPort", retrievalPort);
        ReflectionTestUtils.setField(service, "aiModelService", aiModelService);
        ReflectionTestUtils.setField(service, "userDayCostService", userDayCostService);
        ReflectionTestUtils.setField(service, "adiProperties", new ZhiMeshProperties());

        adminUser = new User();
        adminUser.setId(1L);
        adminUser.setUuid("admin-uuid");
        adminUser.setIsAdmin(true);

        normalUser = new User();
        normalUser.setId(7L);
        normalUser.setUuid("user-uuid-7");
        normalUser.setIsAdmin(false);

        kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setUuid("kb-eval-1");
        kb.setTitle("Eval KB");
        kb.setRetrieveMaxResults(3);
        kb.setRetrieveMinScore(0.5D);
        kb.setRerankTopN(5);
        kb.setIngestTokenEstimator("openai");
        kb.setIsStrict(false);

        answerModel = new AiModel();
        answerModel.setId(1L);
        answerModel.setName("local-test");
        answerModel.setPlatform("stub");
        answerModel.setMaxInputTokens(8192);
        answerModel.setIsFree(true);

        KnowledgeCatalog catalog = mock(KnowledgeCatalog.class);
        when(retrievalPort.catalog()).thenReturn(catalog);
        when(catalog.detail(new KnowledgeCatalog.Detail("kb-eval-1", KnowledgeCatalog.Access.ADMIN))).thenReturn(kb);
        when(aiModelService.getByIdOrThrow(1L)).thenReturn(answerModel);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void rejectsNonAdminCallerBeforeTouchingKnowledgePort() {
        RagEvaluationAskReq req = new RagEvaluationAskReq(
                "q-1", "test question", 1L, 0.2D, RetrievalMode.VECTOR,
                false, true, false);

        assertThatThrownBy(() -> service.evaluateAsk(normalUser, "kb-eval-1", req))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(ErrorEnum.A_USER_NOT_AUTH.getCode());
        verifyNoInteractions(retrievalPort);
    }

    @Test
    void adminEvaluationDelegatesToPortAndReturnsHitDetailsAndConfigSnapshot() {
        KnowledgeFragment fragment = new KnowledgeFragment(
                "Evaluated archive text ZM-EVAL-1", 1, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT, false,
                new KnowledgeSourceRef("kb-eval-1", "Eval KB", "item-1", "chunk-1", "emb-1",
                        List.of("item-1"), List.of("chunk-1")),
                new KnowledgeFragmentScores(0.94D, null, 0.016D, null, Map.of("vector", 1)),
                List.of("vector"), List.of());
        KnowledgeEvaluationResult evalResult = new KnowledgeEvaluationResult(
                KnowledgeRetrievalStatus.HIT,
                List.of(fragment),
                Set.of(KnowledgeRetrievalRoute.VECTOR),
                List.of("item-1"),
                List.of("eval.txt"),
                List.of("chunk-1"),
                List.of(RagEvaluationCandidateResp.builder()
                        .content("Evaluated archive text ZM-EVAL-1")
                        .contentType(KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT)
                        .routes(List.of("vector"))
                        .selected(true)
                        .build()),
                List.of(RagEvaluationRouteResp.builder()
                        .route("vector")
                        .status("SUCCESS")
                        .candidateCount(1)
                        .build()),
                null, null, null, null, 12L, false, false, null, null);
        when(retrievalPort.evaluate(any(KnowledgeEvaluationRequest.class))).thenReturn(evalResult);

        RagEvaluationAskReq req = new RagEvaluationAskReq(
                "q-1", "What is ZM-EVAL-1?", 1L, 0.2D, RetrievalMode.VECTOR,
                false, true, false);
        RagEvaluationAskResp resp = service.evaluateAsk(adminUser, "kb-eval-1", req);

        ArgumentCaptor<KnowledgeEvaluationRequest> captor = ArgumentCaptor.forClass(KnowledgeEvaluationRequest.class);
        verify(retrievalPort).evaluate(captor.capture());
        assertThat(captor.getValue().principal().admin()).isTrue();
        assertThat(captor.getValue().kbUuid()).isEqualTo("kb-eval-1");
        assertThat(captor.getValue().routes()).containsExactly(KnowledgeRetrievalRoute.VECTOR);

        assertThat(resp.getAnswer()).isNull();
        assertThat(resp.getContexts()).containsExactly("Evaluated archive text ZM-EVAL-1");
        assertThat(resp.getRetrievedDocumentIds()).containsExactly("item-1");
        assertThat(resp.getRetrievedDocumentNames()).containsExactly("eval.txt");
        assertThat(resp.getRoutes()).hasSize(1);
        assertThat(resp.getConfigSnapshot()).containsEntry("kbUuid", "kb-eval-1");
    }

    @Test
    void propagatesEvaluationTimeoutFailureDistinctly() {
        when(retrievalPort.evaluate(any())).thenReturn(
                KnowledgeEvaluationResult.failed("TIMEOUT", "evaluation retrieval timed out"));

        RagEvaluationAskReq req = new RagEvaluationAskReq(
                "q-2", "timeout test", 1L, 0.2D, RetrievalMode.VECTOR,
                false, true, false);

        assertThatThrownBy(() -> service.evaluateAsk(adminUser, "kb-eval-1", req))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TIMEOUT");
    }
}
