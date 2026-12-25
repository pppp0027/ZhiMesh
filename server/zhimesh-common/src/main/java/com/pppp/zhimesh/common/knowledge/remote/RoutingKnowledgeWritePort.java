package com.pppp.zhimesh.common.knowledge.remote;

import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.common.knowledge.write.LocalKnowledgeWritePort;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Primary {@link KnowledgeWritePort} router (S5-02).
 * Defaults to local execution; flip {@code zhimesh.knowledge.write-mode=remote}
 * to delegate KB/item metadata and lifecycle mutations to {@code zhimesh-knowledge}.
 */
@Primary
@Component
public class RoutingKnowledgeWritePort implements KnowledgeWritePort {

    private final LocalKnowledgeWritePort localPort;
    private final HttpKnowledgeWritePort remotePort;
    private final KnowledgeServiceProperties properties;

    public RoutingKnowledgeWritePort(LocalKnowledgeWritePort localPort,
                                     HttpKnowledgeWritePort remotePort,
                                     KnowledgeServiceProperties properties) {
        this.localPort = localPort;
        this.remotePort = remotePort;
        this.properties = properties;
    }

    @Override
    public KnowledgeBase saveOrUpdateKnowledgeBase(KbEditReq req, boolean userWorkspaceOnly) {
        return delegate().saveOrUpdateKnowledgeBase(req, userWorkspaceOnly);
    }

    @Override
    public ZhiMeshFile uploadDocument(String kbUuid, Boolean indexAfterUpload, MultipartFile doc,
                                      List<String> indexTypes, boolean userWorkspaceOnly) {
        return delegate().uploadDocument(kbUuid, indexAfterUpload, doc, indexTypes, userWorkspaceOnly);
    }

    @Override
    public List<KbUploadResult> uploadDocuments(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                                List<String> indexTypes, boolean userWorkspaceOnly) {
        return delegate().uploadDocuments(kbUuid, indexAfterUpload, docs, indexTypes, userWorkspaceOnly);
    }

    @Override
    public KnowledgeBaseItem saveOrUpdateItem(KbItemEditReq req, boolean userWorkspaceOnly) {
        return delegate().saveOrUpdateItem(req, userWorkspaceOnly);
    }

    @Override
    public boolean deleteKnowledgeBase(String kbUuid, boolean userWorkspaceOnly) {
        return delegate().deleteKnowledgeBase(kbUuid, userWorkspaceOnly);
    }

    @Override
    public boolean deleteItem(String itemUuid, boolean userWorkspaceOnly) {
        return delegate().deleteItem(itemUuid, userWorkspaceOnly);
    }

    @Override
    public KnowledgeBase transferKnowledgeBase(KbTransferReq req) {
        return delegate().transferKnowledgeBase(req);
    }

    private KnowledgeWritePort delegate() {
        return properties.isRemoteWrite() ? remotePort : localPort;
    }

    @Override
    public void rotateKey(String kbUuid, String encryptedKey) {
        delegate().rotateKey(kbUuid, encryptedKey);
    }

    @Override
    public KeyOwner validateKey(String encryptedKey) {
        return delegate().validateKey(encryptedKey);
    }

    @Override
    public KeyState keyState(String kbUuid, boolean requireManage) {
        return delegate().keyState(kbUuid, requireManage);
    }

    @Override
    public void checkUpload(String kbUuid, boolean userWorkspaceOnly) {
        delegate().checkUpload(kbUuid, userWorkspaceOnly);
    }

    @Override
    public void storeDocument(ParsedDocument document) {
        delegate().storeDocument(document);
    }

    @Override
    public boolean toggleStar(String kbUuid) {
        return delegate().toggleStar(kbUuid);
    }
}
