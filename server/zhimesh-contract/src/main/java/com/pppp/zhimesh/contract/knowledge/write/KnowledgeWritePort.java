package com.pppp.zhimesh.contract.knowledge.write;

import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Unified local write boundary for knowledge-base and document mutations
 * (create/edit, single/batch upload, item edit, delete, and ownership transfer).
 *
 * <p>Consolidates authorization, workspace gating (user workspace vs admin
 * workbench), and post-upload indexing handoff into the knowledge module so
 * controllers no longer scatter direct write calls and ad-hoc privilege checks.
 */
public interface KnowledgeWritePort {

    KnowledgeBase saveOrUpdateKnowledgeBase(KbEditReq req, boolean userWorkspaceOnly);

    ZhiMeshFile uploadDocument(String kbUuid, Boolean indexAfterUpload, MultipartFile doc,
                               List<String> indexTypes, boolean userWorkspaceOnly);

    List<KbUploadResult> uploadDocuments(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                         List<String> indexTypes, boolean userWorkspaceOnly);

    KnowledgeBaseItem saveOrUpdateItem(KbItemEditReq req, boolean userWorkspaceOnly);

    boolean deleteKnowledgeBase(String kbUuid, boolean userWorkspaceOnly);

    boolean deleteItem(String itemUuid, boolean userWorkspaceOnly);

    KnowledgeBase transferKnowledgeBase(KbTransferReq req);

    void rotateKey(String kbUuid, String encryptedKey);

    KeyOwner validateKey(String encryptedKey);

    KeyState keyState(String kbUuid, boolean requireManage);

    record KeyOwner(String kbUuid, Long ownerId) {}

    record KeyState(String encryptedKey, boolean canManage) {
        @Override
        public String toString() {
            return "KeyState[canManage=" + canManage + "]";
        }
    }

    void checkUpload(String kbUuid, boolean userWorkspaceOnly);

    void storeDocument(ParsedDocument document);

    boolean toggleStar(String kbUuid);

    record ParsedDocument(String kbUuid, String itemUuid, Long fileId, String title,
                          String content, boolean userWorkspaceOnly) {}
}
