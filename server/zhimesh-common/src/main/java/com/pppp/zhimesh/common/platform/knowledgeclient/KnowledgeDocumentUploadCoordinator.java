package com.pppp.zhimesh.common.platform.knowledgeclient;

import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.platform.file.FileOperatorContext;
import com.pppp.zhimesh.common.platform.service.FileService;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort.ParsedDocument;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import dev.langchain4j.data.document.Document;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ArrayUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_UPLOAD_FAIL;

/**
 * Core-side coordinator for multipart knowledge document uploads.
 *
 * <p>Persists the uploaded file in core storage, parses text via
 * {@link FileOperatorContext}, and delegates authorization, item persistence,
 * and indexing submission through {@link KnowledgeWritePort} and
 * {@link IndexingTaskPort} without touching knowledge-domain internals.</p>
 */
@Slf4j
@Component
public class KnowledgeDocumentUploadCoordinator {

    private final FileService fileService;
    private final KnowledgeWritePort knowledgeWritePort;
    private final IndexingTaskPort indexingTaskPort;

    public KnowledgeDocumentUploadCoordinator(FileService fileService,
                                              @Lazy KnowledgeWritePort knowledgeWritePort,
                                              @Lazy IndexingTaskPort indexingTaskPort) {
        this.fileService = fileService;
        this.knowledgeWritePort = knowledgeWritePort;
        this.indexingTaskPort = indexingTaskPort;
    }

    public List<KbUploadResult> uploadDocuments(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                                List<String> indexTypes, boolean userWorkspaceOnly) {
        if (ArrayUtils.isEmpty(docs)) {
            return Collections.emptyList();
        }
        knowledgeWritePort.checkUpload(kbUuid, userWorkspaceOnly);
        List<KbUploadResult> result = new ArrayList<>();
        List<String> parsedItemUuids = new ArrayList<>();
        for (MultipartFile doc : docs) {
            try {
                // Parse every file first. Starting one asynchronous indexing job per
                // file would make later files collide with the user's active-job lock.
                UploadedDocument uploaded = parseAndStore(kbUuid, doc, userWorkspaceOnly);
                boolean parsed = uploaded.itemUuid() != null;
                if (parsed) {
                    parsedItemUuids.add(uploaded.itemUuid());
                }
                result.add(KbUploadResult.builder()
                        .fileName(doc.getOriginalFilename())
                        .fileUuid(uploaded.file().getUuid())
                        .itemUuid(uploaded.itemUuid())
                        .parsed(parsed)
                        .indexQueued(false)
                        .message(parsed ? "PARSED" : "UNSUPPORTED_OR_EMPTY")
                        .build());
            } catch (Exception e) {
                log.warn("uploadDocs fail,fileName:{}", doc.getOriginalFilename(), e);
                result.add(KbUploadResult.builder()
                        .fileName(doc.getOriginalFilename())
                        .parsed(false)
                        .indexQueued(false)
                        .message("UPLOAD_OR_PARSE_FAILED")
                        .build());
            }
        }
        if (Boolean.TRUE.equals(indexAfterUpload) && indexTypes != null && !indexTypes.isEmpty() && !parsedItemUuids.isEmpty()) {
            try {
                enqueueUploaded(parsedItemUuids, indexTypes, userWorkspaceOnly);
                result.stream()
                        .filter(KbUploadResult::isParsed)
                        .forEach(item -> item.setIndexQueued(true));
            } catch (Exception e) {
                log.warn("batch upload parsed successfully but indexing queue failed,kbUuid:{}", kbUuid, e);
                result.stream()
                        .filter(KbUploadResult::isParsed)
                        .forEach(item -> item.setMessage("INDEX_QUEUE_FAILED"));
            }
        }
        return result;
    }

    public ZhiMeshFile uploadDocument(String kbUuid, Boolean indexAfterUpload, MultipartFile doc,
                                      List<String> indexTypes, boolean userWorkspaceOnly) {
        knowledgeWritePort.checkUpload(kbUuid, userWorkspaceOnly);
        try {
            UploadedDocument uploaded = parseAndStore(kbUuid, doc, userWorkspaceOnly);
            if (uploaded.itemUuid() != null && Boolean.TRUE.equals(indexAfterUpload)) {
                enqueueUploaded(List.of(uploaded.itemUuid()), indexTypes, userWorkspaceOnly);
            }
            return uploaded.file();
        } catch (Exception exception) {
            log.warn("Upload failed for kbUuid:{}", kbUuid, exception);
            throw new BaseException(A_UPLOAD_FAIL);
        }
    }

    private record UploadedDocument(ZhiMeshFile file, String itemUuid) {
    }

    private UploadedDocument parseAndStore(String kbUuid, MultipartFile doc, boolean userWorkspaceOnly) throws Exception {
        ZhiMeshFile file = fileService.saveFile(doc, false);
        Document document = FileOperatorContext.loadDocument(file);
        if (document == null) {
            return new UploadedDocument(file, null);
        }
        String itemUuid = UuidUtil.createShort();
        ParsedDocument parsed = new ParsedDocument(kbUuid, itemUuid, file.getId(), doc.getOriginalFilename(),
                document.text().replace("\u0000", ""), userWorkspaceOnly);
        knowledgeWritePort.storeDocument(parsed);
        file.setPath(FileOperatorContext.getFileUrl(file));
        return new UploadedDocument(file, itemUuid);
    }

    private void enqueueUploaded(List<String> itemUuids, List<String> indexTypes, boolean userWorkspaceOnly) {
        KnowledgeItemsIndexingCommand command = KnowledgeItemsIndexingCommand.builder()
                .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                .itemUuids(itemUuids)
                .indexTypes(indexTypes)
                .userWorkspaceOnly(userWorkspaceOnly)
                .traceId(TraceContext.current())
                .idempotencyKey(itemUuids.get(0))
                .build();
        if (!indexingTaskPort.submitItems(command).submitted()) {
            throw new BaseException(A_UPLOAD_FAIL);
        }
    }
}
