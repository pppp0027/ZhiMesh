package com.pppp.zhimesh.common.chat.character;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.common.chat.entity.AgentPendingCheckpoint;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.Workflow;
import com.pppp.zhimesh.common.chat.service.WorkflowNodeService;
import com.pppp.zhimesh.common.chat.service.WorkflowService;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.workflow.WfNodeInputConfig;
import com.pppp.zhimesh.common.chat.workflow.WorkflowStarter;
import com.pppp.zhimesh.common.chat.workflow.def.WfNodeIO;
import com.pppp.zhimesh.common.chat.workflow.def.WfNodeIOText;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalGrant;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.AskUserTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.CharacterToolPolicy;
import com.pppp.zhimesh.common.platform.languagemodel.tool.RequestHumanApprovalTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SearchKnowledgeTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRagContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.kernel.enums.WfIODataTypeEnum;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.User;
import dev.langchain4j.model.embedding.EmbeddingModel;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Assembles the request-scoped agentic tool branch, runnable workflow catalog cache,
 * approval/argument-scope policy gates, and suspension sink wiring.
 */
@Slf4j
@Service
public class CharacterChatAgenticAssembler {

    private static final int RUNNABLE_WORKFLOW_QUERY_LIMIT = 100;

    private final EmbeddingModel embeddingModel;
    private final WorkflowService workflowService;
    private final WorkflowNodeService workflowNodeService;
    private final WorkflowStarter workflowStarter;
    private final KnowledgeRetrievalPort knowledgeRetrievalPort;
    private final ZhiMeshProperties adiProperties;
    private final CharacterChatCheckpointCoordinator checkpointCoordinator;

    /**
     * Per-user cache of the runnable workflow catalog (30s expire-after-write, immutable entries).
     */
    private final Cache<Long, List<RunWorkflowTool.WorkflowOption>> runnableWorkflowCatalogCache =
            CacheBuilder.newBuilder().expireAfterWrite(30, TimeUnit.SECONDS).build();

    @Autowired
    public CharacterChatAgenticAssembler(EmbeddingModel embeddingModel,
                                         WorkflowService workflowService,
                                         WorkflowNodeService workflowNodeService,
                                         WorkflowStarter workflowStarter,
                                         @Nullable KnowledgeRetrievalPort knowledgeRetrievalPort,
                                         @Nullable ZhiMeshProperties adiProperties,
                                         CharacterChatCheckpointCoordinator checkpointCoordinator) {
        this.embeddingModel = embeddingModel;
        this.workflowService = workflowService;
        this.workflowNodeService = workflowNodeService;
        this.workflowStarter = workflowStarter;
        this.knowledgeRetrievalPort = knowledgeRetrievalPort;
        this.adiProperties = adiProperties;
        this.checkpointCoordinator = checkpointCoordinator;
    }

    /**
     * Determine whether agentic mode is effective for the character under the global fallback switch.
     */
    public boolean isAgenticEffective(Character character) {
        return resolveAgentSettings().isDefaultAgenticEnabled()
                && Boolean.TRUE.equals(character.getIsAgentic());
    }

    /**
     * Assemble the agentic tool set, request-scoped {@link ToolContext}, suspension budget/approval
     * grant inheritance, and MCP policy gates onto the chat request.
     */
    public ToolContext assembleAgenticBranch(ChatContext chatContext,
                                             Character character,
                                             User user,
                                             AskReq askReq,
                                             List<KbInfoResp> filteredKb,
                                             List<AuthorizedKnowledgeBase> authorizedKbs,
                                             Set<Long> allowedSystemKbIds,
                                             AbstractLLMService llmService,
                                             AgentPendingCheckpoint resumeCheckpoint,
                                             boolean resumed,
                                             SseAskParam sseAskParam,
                                             ChatModelRequest chatRequestParams,
                                             boolean agenticEffective) {
        CharacterToolPolicy toolPolicy = CharacterToolPolicy.fromCharacter(character);
        List<RunWorkflowTool.WorkflowOption> runnableWorkflows =
                agenticEffective ? listRunnableWorkflowOptions(user) : List.of();
        List<ToolExecutor> builtinTools = agenticEffective
                ? buildBuiltinTools(filteredKb, runnableWorkflows, toolPolicy)
                : List.of();
        ToolContext toolContext = CollectionUtils.isNotEmpty(builtinTools)
                ? buildAgenticToolContext(character, user, filteredKb, authorizedKbs, allowedSystemKbIds,
                llmService, chatContext.shortTermMemoryId())
                : null;
        if (null != toolContext) {
            if (resumed && null != resumeCheckpoint.getSuspensionCount()) {
                toolContext.setSuspensionCount(resumeCheckpoint.getSuspensionCount());
            }
            if (resumed && StringUtils.isNotBlank(resumeCheckpoint.getApprovalGrant())) {
                if (StringUtils.startsWith(askReq.getPrompt(), ApprovalRequiredDecorator.REJECTION_MARKER_PREFIX)) {
                    log.info("Resume answer carries the approval rejection marker, approval grant not armed, checkpointId:{}",
                            resumeCheckpoint.getId());
                } else {
                    toolContext.setApprovalGrant(ApprovalGrant.fromJson(resumeCheckpoint.getApprovalGrant()));
                }
            }
            checkpointCoordinator.wireSuspensionSink(toolContext, chatContext, character, user);
            chatRequestParams.setBuiltinTools(builtinTools);
            sseAskParam.setToolContext(toolContext);
            log.info("Agentic mode enabled, characterId:{}, kbCount:{}, runnableWorkflowCount:{}, builtinToolNames:{}, resumed:{}",
                    character.getId(), filteredKb.size(), runnableWorkflows.size(),
                    builtinTools.stream().map(tool -> tool.spec().name()).toList(), resumed);
        }
        if (agenticEffective && CollectionUtils.isNotEmpty(toolPolicy.getApprovalRequiredMcpTools())) {
            chatRequestParams.setApprovalRequiredTools(toolPolicy.getApprovalRequiredMcpTools());
        }
        if (agenticEffective && !toolPolicy.getArgConstraints().isEmpty()) {
            chatRequestParams.setArgConstraints(toolPolicy.getArgConstraints());
        }
        return toolContext;
    }

    long resolveRunWorkflowInternalTimeoutMs() {
        ZhiMeshProperties.Agent agentSettings = resolveAgentSettings();
        return Math.max(1_000L, agentSettings.getToolTimeoutMs() - 5_000L);
    }

    private ToolContext buildAgenticToolContext(Character character,
                                                User user,
                                                List<KbInfoResp> filteredKb,
                                                List<AuthorizedKnowledgeBase> authorizedKbs,
                                                Set<Long> allowedSystemKbIds,
                                                AbstractLLMService llmService,
                                                String shortTermMemoryId) {
        boolean hasKnowledgeBases = CollectionUtils.isNotEmpty(filteredKb);
        ToolContext.ToolContextBuilder builder = ToolContext.builder()
                .user(user)
                .characterId(character.getId())
                .memoryId(shortTermMemoryId)
                .toolTraces(new ArrayList<>())
                .refCollector(new ArrayList<>())
                .knowledgeRefCollector(new ArrayList<>());
        if (hasKnowledgeBases) {
            builder.ragContext(ToolRagContext.builder()
                    .filteredKb(filteredKb)
                    .llmService(llmService)
                    .embeddingModel(embeddingModel)
                    .knowledgeRetrievalPort(knowledgeRetrievalPort)
                    .authorizedKnowledgeBases(authorizedKbs)
                    .allowedSystemKbIds(allowedSystemKbIds)
                    .build());
        }
        return builder.build();
    }

    private List<RunWorkflowTool.WorkflowOption> listRunnableWorkflowOptions(User user) {
        List<RunWorkflowTool.WorkflowOption> cached = runnableWorkflowCatalogCache.getIfPresent(user.getId());
        if (null != cached) {
            return cached;
        }
        List<RunWorkflowTool.WorkflowOption> options = listRunnableWorkflowOptionsUncached(user);
        runnableWorkflowCatalogCache.put(user.getId(), options);
        return options;
    }

    private List<RunWorkflowTool.WorkflowOption> listRunnableWorkflowOptionsUncached(User user) {
        List<Workflow> workflows = workflowService.listRunnableForUser(user, RUNNABLE_WORKFLOW_QUERY_LIMIT);
        if (CollectionUtils.isEmpty(workflows)) {
            return List.of();
        }
        Map<Long, WfNodeInputConfig> startInputConfigs = workflowNodeService.getStartNodeInputConfigs(
                workflows.stream().map(Workflow::getId).toList());
        return workflows.stream()
                .map(workflow -> toRunnableWorkflowOption(workflow, startInputConfigs.get(workflow.getId())))
                .toList();
    }

    private static RunWorkflowTool.WorkflowOption toRunnableWorkflowOption(Workflow workflow,
                                                                           WfNodeInputConfig startInputConfig) {
        String inputParamName = null;
        Integer inputMaxLength = null;
        List<RunWorkflowTool.WorkflowParamInfo> params = new ArrayList<>();
        if (null != startInputConfig && CollectionUtils.isNotEmpty(startInputConfig.getUserInputs())) {
            for (WfNodeIO inputDef : startInputConfig.getUserInputs()) {
                params.add(new RunWorkflowTool.WorkflowParamInfo(inputDef.getName(),
                        StringUtils.defaultIfBlank(inputDef.getTitle(), inputDef.getName()),
                        inputDef.getType(), Boolean.TRUE.equals(inputDef.getRequired())));
                if (null == inputParamName && WfIODataTypeEnum.TEXT.getValue().equals(inputDef.getType())) {
                    inputParamName = inputDef.getName();
                    if (inputDef instanceof WfNodeIOText textDef && null != textDef.getMaxLength()) {
                        inputMaxLength = textDef.getMaxLength();
                    }
                }
            }
        }
        return new RunWorkflowTool.WorkflowOption(workflow.getTitle(), workflow.getUuid(),
                inputParamName, inputMaxLength, workflow.getRemark(), params);
    }

    private List<ToolExecutor> buildBuiltinTools(List<KbInfoResp> filteredKb,
                                                 List<RunWorkflowTool.WorkflowOption> runnableWorkflows,
                                                 CharacterToolPolicy toolPolicy) {
        List<ToolExecutor> builtinTools = new ArrayList<>();
        if (CollectionUtils.isNotEmpty(filteredKb) && toolPolicy.isBuiltinAllowed(SearchKnowledgeTool.NAME)) {
            builtinTools.add(new SearchKnowledgeTool());
        }
        if (CollectionUtils.isNotEmpty(runnableWorkflows) && toolPolicy.isBuiltinAllowed(RunWorkflowTool.NAME)) {
            builtinTools.add(new RunWorkflowTool(workflowStarter, runnableWorkflows,
                    resolveRunWorkflowInternalTimeoutMs()));
        }
        if (toolPolicy.isBuiltinAllowed(AskUserTool.NAME)) {
            builtinTools.add(new AskUserTool());
        }
        if (toolPolicy.isBuiltinAllowed(RequestHumanApprovalTool.NAME)) {
            builtinTools.add(new RequestHumanApprovalTool());
        }
        return builtinTools;
    }

    private ZhiMeshProperties.Agent resolveAgentSettings() {
        return null != adiProperties && null != adiProperties.getAgent()
                ? adiProperties.getAgent() : new ZhiMeshProperties.Agent();
    }
}
