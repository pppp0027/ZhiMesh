package com.pppp.zhimesh.knowledge.kb;

import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemCleanupService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link LocalKnowledgeWritePort}:
 * verifies all write entrypoints enforce workspace gating and delegate cleanly.
 */
class LocalKnowledgeWritePortTest {

    private KnowledgeBaseLifecycleService lifecycleService;
    private KnowledgeBaseAuthorizationService authorizationService;
    private KnowledgeBaseQueryService queryService;
    private KnowledgeBaseStatisticService statisticService;
    private KnowledgeBaseApiKeyService apiKeyService;
    private KnowledgeBaseItemService knowledgeBaseItemService;
    private KnowledgeBaseItemCleanupService knowledgeBaseItemCleanupService;
    private LocalKnowledgeWritePort port;
    private ApplicationContext previousContext;

    @BeforeEach
    void setUp() {
        lifecycleService = mock(KnowledgeBaseLifecycleService.class);
        authorizationService = mock(KnowledgeBaseAuthorizationService.class);
        queryService = mock(KnowledgeBaseQueryService.class);
        statisticService = mock(KnowledgeBaseStatisticService.class);
        apiKeyService = mock(KnowledgeBaseApiKeyService.class);
        knowledgeBaseItemService = mock(KnowledgeBaseItemService.class);
        knowledgeBaseItemCleanupService = mock(KnowledgeBaseItemCleanupService.class);
        port = new LocalKnowledgeWritePort(
                lifecycleService, authorizationService, queryService,
                statisticService, apiKeyService, knowledgeBaseItemService,
                knowledgeBaseItemCleanupService);

        ApplicationContext ctx = mock(ApplicationContext.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(), any(), any())).thenReturn("Error");
        when(ctx.getBean(MessageSource.class)).thenReturn(messageSource);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", ctx);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void routesUserWorkspaceAndAdminKnowledgeBaseWritesSeparately() {
        KbEditReq req = new KbEditReq();
        port.saveOrUpdateKnowledgeBase(req, true);
        verify(lifecycleService).saveOrUpdateForUserWorkspace(req);

        port.saveOrUpdateKnowledgeBase(req, false);
        verify(lifecycleService).saveOrUpdate(req);

        port.deleteKnowledgeBase("kb-1", true);
        verify(lifecycleService).softDeleteForUserWorkspace("kb-1");

        port.deleteKnowledgeBase("kb-2", false);
        verify(lifecycleService).softDelete("kb-2");

        KbTransferReq transferReq = new KbTransferReq();
        KnowledgeBase transferred = new KnowledgeBase();
        when(lifecycleService.transfer(transferReq)).thenReturn(transferred);
        assertThat(port.transferKnowledgeBase(transferReq)).isSameAs(transferred);
    }

    @Test
    void gatesItemWriteAndDeleteThroughUserWorkspaceCheck() {
        KbItemEditReq createReq = new KbItemEditReq();
        createReq.setKbUuid("kb-1");
        port.saveOrUpdateItem(createReq, true);
        verify(authorizationService).checkUserWorkspaceWritePrivilege("kb-1");
        verify(knowledgeBaseItemService).saveOrUpdate(createReq);

        KbItemEditReq updateMissing = new KbItemEditReq();
        updateMissing.setId(99L);
        when(knowledgeBaseItemService.getById(99L)).thenReturn(null);
        assertThatThrownBy(() -> port.saveOrUpdateItem(updateMissing, true))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(A_DATA_NOT_FOUND.getCode());

        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setUuid("item-1");
        item.setKbUuid("kb-1");
        when(knowledgeBaseItemService.getEnable("item-1")).thenReturn(item);
        when(knowledgeBaseItemCleanupService.softDelete("item-1")).thenReturn(true);
        assertThat(port.deleteItem("item-1", true)).isTrue();
        verify(authorizationService, times(2)).checkUserWorkspaceWritePrivilege("kb-1");
        verify(knowledgeBaseItemCleanupService).softDelete("item-1");
    }

    @Test
    void rejectsDirectMultipartUploadsBecauseCoreCoordinatesUploads() {
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hello".getBytes());
        assertThatThrownBy(() -> port.uploadDocument("kb-1", true, file, List.of("embedding"), true))
                .isInstanceOf(UnsupportedOperationException.class);

        MultipartFile[] files = new MultipartFile[]{file};
        assertThatThrownBy(() -> port.uploadDocuments("kb-1", true, files, List.of("embedding"), true))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
