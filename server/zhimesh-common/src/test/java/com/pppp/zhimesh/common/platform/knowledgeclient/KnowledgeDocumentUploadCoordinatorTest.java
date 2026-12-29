package com.pppp.zhimesh.common.platform.knowledgeclient;

import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.file.FileOperatorContext;
import com.pppp.zhimesh.common.platform.file.IFileOperator;
import com.pppp.zhimesh.common.platform.service.FileService;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeDocumentUploadCoordinatorTest {

    private FileService fileService;
    private KnowledgeWritePort writePort;
    private IndexingTaskPort indexingTaskPort;
    private KnowledgeDocumentUploadCoordinator coordinator;

    @BeforeEach
    void setUp() {
        fileService = mock(FileService.class);
        writePort = mock(KnowledgeWritePort.class);
        indexingTaskPort = mock(IndexingTaskPort.class);
        coordinator = new KnowledgeDocumentUploadCoordinator(fileService, writePort, indexingTaskPort);
        User user = new User();
        user.setId(7L);
        user.setUuid("user-7");
        user.setIsAdmin(false);
        ThreadContext.setCurrentUser(user);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
    }

    @Test
    void emptyUploadReturnsEmptyWithoutCallingPorts() {
        List<KbUploadResult> results = coordinator.uploadDocuments(
                "kb-1", true, new MultipartFile[0], List.of("embedding"), true);
        assertThat(results).isEmpty();
        verifyNoInteractions(fileService, writePort, indexingTaskPort);
    }

    @Test
    void singleUploadChecksWritePrivilegeParsesAndSubmitsIndexing() {
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hello".getBytes());
        ZhiMeshFile saved = new ZhiMeshFile();
        saved.setId(11L);
        saved.setUuid("file-11");
        saved.setExt("txt");
        when(fileService.saveFile(eq(file), eq(false))).thenReturn(saved);
        when(indexingTaskPort.submitItems(any())).thenReturn(
                new IndexingSubmissionResult(true, 1, java.util.Set.of("kb-1"), "batch-1", "task-1", false));

        try (var fileOps = org.mockito.Mockito.mockStatic(FileOperatorContext.class)) {
            fileOps.when(() -> FileOperatorContext.loadDocument(saved))
                    .thenReturn(dev.langchain4j.data.document.Document.from("hello world"));
            fileOps.when(() -> FileOperatorContext.getFileUrl(saved)).thenReturn("/files/file-11");

            ZhiMeshFile result = coordinator.uploadDocument("kb-1", true, file, List.of("embedding"), true);

            verify(writePort).checkUpload("kb-1", true);
            verify(fileService).saveFile(file, false);
            verify(writePort).storeDocument(any());
            verify(indexingTaskPort).submitItems(any());
            assertThat(result).isSameAs(saved);
            assertThat(result.getPath()).isEqualTo("/files/file-11");
        }
    }

    @Test
    void routingWritePortDelegatesMultipartUploadsToCoordinator() {
        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hello".getBytes());
        KnowledgeDocumentUploadCoordinator mockCoordinator = mock(KnowledgeDocumentUploadCoordinator.class);
        RoutingKnowledgeWritePort router = new RoutingKnowledgeWritePort(
                mock(KnowledgeWritePort.class),
                mock(HttpKnowledgeWritePort.class),
                mockCoordinator,
                new com.pppp.zhimesh.common.platform.config.KnowledgeServiceProperties());

        router.uploadDocument("kb-1", true, file, List.of("embedding"), true);
        verify(mockCoordinator).uploadDocument("kb-1", true, file, List.of("embedding"), true);

        MultipartFile[] files = new MultipartFile[]{file};
        router.uploadDocuments("kb-1", true, files, List.of("embedding"), false);
        verify(mockCoordinator).uploadDocuments("kb-1", true, files, List.of("embedding"), false);
    }
}
