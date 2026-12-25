package com.pppp.zhimesh.common.chat.workflow.node.knowledgeretrieval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.common.platform.entity.TeamMember;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.chat.entity.WorkflowComponent;
import com.pppp.zhimesh.common.chat.entity.WorkflowNode;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.enums.KbOwnerTypeEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.common.platform.mapper.TeamMemberMapper;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.workflow.NodeProcessResult;
import com.pppp.zhimesh.common.chat.workflow.WfNodeState;
import com.pppp.zhimesh.common.chat.workflow.WfState;
import com.pppp.zhimesh.common.chat.workflow.data.NodeIOData;
import com.pppp.zhimesh.common.chat.workflow.metrics.KnowledgeRetrievalMetrics;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeRetrievalNodeTest {

    @Test
    void allowsOwnedKnowledgeBasesButNeverForeignPrivateOrSystemKnowledgeBases() {
        User owner = new User();
        owner.setId(7L);
        KnowledgeBaseAccessService accessService = accessServiceReturningNoMembership();

        KnowledgeBase owned = knowledgeBase(false, 7L);
        KnowledgeBase foreign = knowledgeBase(false, 8L);
        KnowledgeBase system = knowledgeBase(true, 7L);

        assertTrue(KnowledgeRetrievalNode.canRead(owned, owner, accessService));
        // 他人的个人库不再有"公开"逃生门：非 owner 一律不可读
        assertFalse(KnowledgeRetrievalNode.canRead(foreign, owner, accessService));
        assertFalse(KnowledgeRetrievalNode.canRead(system, owner, accessService));
    }

    @Test
    void allowsTeamKnowledgeBasesForMembersAndCompanyKnowledgeBasesForEveryone() {
        User user = new User();
        user.setId(7L);
        KnowledgeBaseAccessService accessService = accessServiceReturningNoMembership();

        KnowledgeBase teamKb = knowledgeBase(false, 8L);
        teamKb.setOwnerType(KbOwnerTypeEnum.TEAM.getValue());
        teamKb.setTeamId(5L);
        KnowledgeBase companyKb = knowledgeBase(false, 9L);
        companyKb.setOwnerType(KbOwnerTypeEnum.COMPANY.getValue());

        assertFalse(KnowledgeRetrievalNode.canRead(teamKb, user, accessService));

        KnowledgeBaseAccessService memberAccessService = accessServiceWithMembership(5L, 7L, "READER");
        assertTrue(KnowledgeRetrievalNode.canRead(teamKb, user, memberAccessService));
        assertTrue(KnowledgeRetrievalNode.canRead(companyKb, user, accessService));
    }

    private static KnowledgeBaseAccessService accessServiceReturningNoMembership() {
        TeamMemberMapper teamMemberMapper = mock(TeamMemberMapper.class);
        when(teamMemberMapper.selectOne(any())).thenReturn(null);
        KnowledgeBaseAccessService accessService = new KnowledgeBaseAccessService();
        ReflectionTestUtils.setField(accessService, "teamMemberMapper", teamMemberMapper);
        return accessService;
    }

    private static KnowledgeBaseAccessService accessServiceWithMembership(long teamId, long userId, String role) {
        TeamMember membership = new TeamMember();
        membership.setTeamId(teamId);
        membership.setUserId(userId);
        membership.setRole(role);
        TeamMemberMapper teamMemberMapper = mock(TeamMemberMapper.class);
        when(teamMemberMapper.selectOne(any())).thenReturn(membership);
        KnowledgeBaseAccessService accessService = new KnowledgeBaseAccessService();
        ReflectionTestUtils.setField(accessService, "teamMemberMapper", teamMemberMapper);
        return accessService;
    }

    @Test
    void addsBm25OnlyWhenTheEntireAuthorizedScopeIsReady() {
        Set<String> authorizedScope = Set.of("kb-1", "kb-2");
        KnowledgeCatalog catalog = mock(KnowledgeCatalog.class);
        when(catalog.readyKnowledgeBases(authorizedScope)).thenReturn(authorizedScope);

        Set<RetrievalRoute> routes = KnowledgeRetrievalNode.availableRoutes(
                authorizedScope, true, true, catalog);

        assertEquals(Set.of(RetrievalRoute.VECTOR, RetrievalRoute.GRAPH, RetrievalRoute.BM25), routes);
        verify(catalog).readyKnowledgeBases(authorizedScope);
    }

    @Test
    void fallsBackToEstablishedRoutesWhenBm25IsNotReady() {
        Set<String> authorizedScope = Set.of("kb-1", "kb-2");
        KnowledgeCatalog catalog = mock(KnowledgeCatalog.class);
        when(catalog.readyKnowledgeBases(authorizedScope)).thenReturn(Set.of("kb-1"));

        Set<RetrievalRoute> routes = KnowledgeRetrievalNode.availableRoutes(
                authorizedScope, true, true, catalog);

        assertEquals(Set.of(RetrievalRoute.VECTOR, RetrievalRoute.GRAPH), routes);
    }

    @Test
    void doesNotCheckReadinessWhenBm25RetrieverIsNotConfigured() {
        KnowledgeCatalog catalog = mock(KnowledgeCatalog.class);

        Set<RetrievalRoute> routes = KnowledgeRetrievalNode.availableRoutes(
                Set.of("kb-1"), false, false, catalog);

        assertEquals(Set.of(RetrievalRoute.VECTOR), routes);
        verifyNoInteractions(catalog);
    }

    @Test
    void onProcessMapsConfigReturnsFragmentsAndDistinguishesNoHitUnauthorizedAndFailure() {
        ApplicationContext previousContext =
                (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ApplicationContext mockContext = mock(ApplicationContext.class);
        KnowledgeRetrievalPort port = mock(KnowledgeRetrievalPort.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(), any(), any())).thenReturn("Data not found");
        when(mockContext.getBean(KnowledgeRetrievalPort.class)).thenReturn(port);
        when(mockContext.getBean(MessageSource.class)).thenReturn(messageSource);
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", mockContext);
        try {
            User caller = new User();
            caller.setId(7L);
            caller.setUuid("u-7");
            caller.setIsAdmin(false);

            ObjectNode config = JsonUtil.createObjectNode();
            config.put("knowledge_base_uuid", "kb-wf-1");
            config.put("score", 0.65D);
            config.put("top_n", 4);
            config.put("is_strict", true);
            config.put("default_response", "fallback-empty");

            // 1. HIT
            AuthorizedKnowledgeBase kb = new AuthorizedKnowledgeBase(
                    11L, "kb-wf-1", "WF KB", "", false, 4, true, 2);
            KnowledgeFragment f1 = new KnowledgeFragment("PartA-", 1, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT,
                    false, new KnowledgeSourceRef("kb-wf-1", "WF KB", "i1", "c1", "e1", List.of("i1"), List.of("c1")),
                    new KnowledgeFragmentScores(0.9D, null, null, null, Map.of("vector", 1)), List.of("vector"), List.of());
            KnowledgeFragment f2 = new KnowledgeFragment("PartB", 2, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT,
                    false, new KnowledgeSourceRef("kb-wf-1", "WF KB", "i2", "c2", "e2", List.of("i2"), List.of("c2")),
                    new KnowledgeFragmentScores(0.8D, null, null, null, Map.of("vector", 2)), List.of("vector"), List.of());
            when(port.retrieve(any(KnowledgeRetrievalRequest.class)))
                    .thenReturn(KnowledgeRetrievalResult.hit(List.of(kb), List.of(f1, f2), KnowledgeTypedReferences.empty()));

            WfNodeState hitState = nodeStateWithInput("archive query");
            KnowledgeRetrievalNode hitNode = buildNode(config, caller, hitState);
            NodeProcessResult hitResult = hitNode.onProcess();

            ArgumentCaptor<KnowledgeRetrievalRequest> reqCaptor = ArgumentCaptor.forClass(KnowledgeRetrievalRequest.class);
            verify(port).retrieve(reqCaptor.capture());
            assertThat(reqCaptor.getValue().principal().userId()).isEqualTo(7L);
            assertThat(reqCaptor.getValue().candidateKbUuids()).containsExactly("kb-wf-1");
            assertThat(reqCaptor.getValue().allowedSystemKbIds()).isEmpty();
            assertThat(reqCaptor.getValue().strategy().maxResults()).isEqualTo(4);
            assertThat(reqCaptor.getValue().strategy().minScore()).isEqualTo(0.65D);
            assertThat(reqCaptor.getValue().strategy().strict()).isTrue();
            assertThat(reqCaptor.getValue().strategy().useAllAvailableRoutes()).isTrue();
            assertThat(reqCaptor.getValue().strategy().rerankEnabled()).isFalse();
            assertThat(hitResult.getContent().get(0).valueToString()).isEqualTo("PartA-PartB");
            assertThat(((KnowledgeRetrievalMetrics) hitState.getMetrics()).getRetrievalCount()).isEqualTo(2);

            // 2. NO_HIT -> default_response
            when(port.retrieve(any())).thenReturn(KnowledgeRetrievalResult.noHit(List.of(kb), true));
            WfNodeState missState = nodeStateWithInput("absent query");
            NodeProcessResult missResult = buildNode(config, caller, missState).onProcess();
            assertThat(missResult.getContent().get(0).valueToString()).isEqualTo("fallback-empty");
            assertThat(((KnowledgeRetrievalMetrics) missState.getMetrics()).getRetrievalCount()).isZero();

            // 3. UNAUTHORIZED -> BaseException(A_DATA_NOT_FOUND)
            when(port.retrieve(any())).thenReturn(KnowledgeRetrievalResult.unauthorized());
            assertThatThrownBy(() -> buildNode(config, caller, nodeStateWithInput("secret query")).onProcess())
                    .isInstanceOf(BaseException.class)
                    .extracting(ex -> ((BaseException) ex).getCode())
                    .isEqualTo(ErrorEnum.A_DATA_NOT_FOUND.getCode());

            // 4. FAILED (TIMEOUT) -> throws IllegalStateException with code
            when(port.retrieve(any())).thenReturn(KnowledgeRetrievalResult.failed(
                    List.of(kb), "TIMEOUT", "knowledge service timed out"));
            assertThatThrownBy(() -> buildNode(config, caller, nodeStateWithInput("slow query")).onProcess())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("TIMEOUT");
        } finally {
            ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        }
    }

    private static WfNodeState nodeStateWithInput(String inputText) {
        WfNodeState state = new WfNodeState();
        state.getInputs().add(NodeIOData.createByText("input", "input", inputText));
        return state;
    }

    private static KnowledgeRetrievalNode buildNode(ObjectNode config, User caller, WfNodeState nodeState) {
        WorkflowNode def = new WorkflowNode();
        def.setNodeConfig(config);
        WfState wfState = mock(WfState.class);
        when(wfState.getUser()).thenReturn(caller);
        return new KnowledgeRetrievalNode(new WorkflowComponent(), def, wfState, nodeState);
    }

    private static KnowledgeBase knowledgeBase(boolean isSystem, Long ownerId) {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        knowledgeBase.setIsSystem(isSystem);
        knowledgeBase.setOwnerId(ownerId);
        return knowledgeBase;
    }
}
