package com.pppp.zhimesh.chat.controller.externalapi.v1;

import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.chat.dto.KbQaDto;
import com.pppp.zhimesh.common.chat.dto.QARecordReq;
import com.pppp.zhimesh.common.chat.dto.extapi.ExtApiKbQaReq;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Access;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Detail;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaAskService;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.apache.commons.lang3.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_MODEL_NOT_AVAILABLE;

@Tag(name = "External API - Knowledge Base")
@RestController
@RequestMapping("/ext/v1/knowledge")
@Validated
public class ExtKnowledgeBaseController {

    @Resource
    private KnowledgeBaseQaAskService knowledgeBaseQaAskService;

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @Resource
    private KnowledgeBaseQaService knowledgeBaseQaService;

    @Resource
    private AiModelService aiModelService;

    @Operation(summary = "Knowledge base Q&A")
    @PostMapping
    public Object knowledgeBaseQa(@RequestBody @Validated ExtApiKbQaReq req) {
        User user = ThreadContext.getCurrentUser();
        String kbUuid = ThreadContext.getExtApiEntityUuid();

        KnowledgeBase knowledgeBase = retrieval.catalog().detail(new Detail(kbUuid, Access.EXTERNAL_OWNER));

        QARecordReq qaRecordReq = new QARecordReq();
        qaRecordReq.setQuestion(req.getQuery());

        if (StringUtils.isNotBlank(req.getModel())) {
            AiModel aiModel = aiModelService.getByName(req.getModel());
            if (null == aiModel || !aiModel.getIsEnable()) {
                throw new BaseException(A_MODEL_NOT_AVAILABLE);
            }
            qaRecordReq.setModelName(req.getModel());
        }

        KbQaDto qaDto = knowledgeBaseQaService.add(knowledgeBase, qaRecordReq);

        if ("blocking".equalsIgnoreCase(req.getResponseMode())) {
            return knowledgeBaseQaAskService.blockingAsk(user, knowledgeBase, qaDto);
        }

        return knowledgeBaseQaAskService.sseAsk(qaDto.getUuid());
    }
}
