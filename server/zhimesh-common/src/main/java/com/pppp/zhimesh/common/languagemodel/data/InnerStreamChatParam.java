package com.pppp.zhimesh.common.languagemodel.data;

import com.pppp.zhimesh.common.entity.User;
import com.pppp.zhimesh.common.interfaces.TriConsumer;
import com.pppp.zhimesh.common.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.languagemodel.tool.LoopControlState;
import com.pppp.zhimesh.common.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.vo.AnswerMeta;
import com.pppp.zhimesh.common.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.vo.PromptMeta;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Builder
@Data
public class InnerStreamChatParam {
    private String uuid;
    /**
     * SSE 请求标识，用于从注册中心获取 SseEmitter
     * <p>
     * SSE request identifier, used to look up SseEmitter from the registry.
     * </p>
     */
    private String sseUuid;
    private List<McpClient> mcpClients;
    /**
     * Tools discovered once for this streaming request, keyed by tool name and
     * covering both MCP and builtin executors. The same mapping is reused when
     * executing tool calls, including recursive tool-call rounds.
     */
    private Map<String, ToolExecutor> toolExecutorMap;
    /**
     * 请求级工具执行上下文，一次流式请求构造一次，贯穿所有递归工具调用轮次
     * <p>
     * Request-scoped tool execution context, constructed once per streaming
     * request and shared across all recursive tool-call rounds.
     */
    private ToolContext toolContext;
    private StreamingChatModel streamingChatModel;
    private ChatRequest chatRequest;
    private Integer answerContentType;
    private TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> consumer;
    private User user;
    @Builder.Default
    private int toolCallDepth = 0;
    /**
     * 工具循环达上限后的"无工具收尾轮"标记：置位后请求不再携带工具规格，模型只能
     * 直接作答；若收尾轮仍返回工具请求（提供商级异常）则按错误终止，绝不无限循环
     * <p>
     * Flag for the tool-less wrap-up round entered after the tool loop hits its
     * cap: the request carries no tool specifications so the model can only
     * answer directly; a wrap-up round that still returns tool requests
     * (provider-level anomaly) terminates as an error and never loops forever.
     */
    @Builder.Default
    private boolean toollessFinalRound = false;
    /**
     * 循环控制层请求级状态（agent-loop-closure T4）：装配处判档后随参数贯穿整条
     * 流式循环，终答收敛点（nudge/Tier1）读取。null = 本请求循环控制未生效（总闸
     * 关/非 agentic/恢复轮/无 MCP 工具/快路径命中），路径与改造前逐字节一致
     * <p>
     * Request-scoped state of the loop-control layer (agent-loop-closure T4):
     * resolved once at assembly and carried through the whole streaming loop,
     * read by the final-answer convergence points (nudge / Tier1). null means
     * loop control is not engaged for this request (master switch off /
     * non-agentic / a resumed round / no MCP tools / fast path hit) and the
     * path stays byte-for-byte as before the change.
     */
    private LoopControlState loopControlState;
    /**
     * F1 正文缓冲标志（逐轮重判）：仅 TOOL_FIRST 档 depth==0 且非收尾轮的流式轮为
     * true——该轮可能在终答收敛点被 nudge/Tier1 打回，已直发的正文无法撤回（用户看到
     * 两段粘连，且与落库正文永久分叉）。置位时 onPartialResponse 只攒进
     * {@link #partialTextBuffer} 不直发；收敛点裁决：打回 → 丢弃（坏答案不出门，
     * SSE==落库），接受/工具轮 → flush（文本先于工具事件/DONE/meta）。每轮在
     * innerStreamingChat 发起 chat() 前重判，递归轮自行决定；FAST/DEEP/depth&gt;0/
     * 收尾轮/无循环控制请求恒为 false，onPartialResponse 路径与改造前逐字节一致
     * <p>
     * F1 text-buffering flag (re-judged every round): true only for a
     * TOOL_FIRST depth==0 non-wrap-up streaming round — such a round may be
     * bounced back by the nudge / Tier1 at the final-answer convergence point,
     * and text already streamed cannot be recalled (the user sees two glued
     * answers, permanently forked from the persisted one). While set,
     * onPartialResponse only appends to {@link #partialTextBuffer} without
     * direct sends; the convergence points rule the outcome — bounced →
     * discarded (the bad answer never leaves, SSE == persisted answer),
     * accepted / tool round → flushed (text before tool events / DONE / meta).
     * Re-judged before chat() is issued in innerStreamingChat each round, and
     * recursive rounds decide for themselves; FAST / DEEP / depth&gt;0 /
     * wrap-up rounds / requests without loop control are always false and the
     * onPartialResponse path stays byte-for-byte as before.
     */
    private boolean partialTextBuffered;
    /**
     * F1 正文缓冲区（请求级载体，随 {@link #partialTextBuffered} 置位逐轮攒写）：
     * flush 时一次性直发后清空，discard 时直接清空；缓冲为空时 flush/discard 均是
     * 无害 no-op。final 内联初始化——每请求一个实例，不进 builder、不可替换
     * <p>
     * F1 text buffer (the request-scoped carrier, appended per round while
     * {@link #partialTextBuffered} is set): flushed in one direct send then
     * cleared, or cleared outright on discard; with an empty buffer both flush
     * and discard are harmless no-ops. Final with an inline initializer — one
     * instance per request, excluded from the builder and never replaced.
     */
    private final StringBuilder partialTextBuffer = new StringBuilder();
    /**
     * 本请求的模型装配参数：流式循环内发起 Tier1 判定调用时用它经
     * buildChatLLM 构建当前服务的阻塞 ChatModel（判定是同步小调用，不能复用流式
     * 模型）。循环控制未生效时该字段无人读取
     * <p>
     * The model-builder properties of this request: the Tier1 verdict call
     * issued inside the streaming loop uses them via buildChatLLM to build
     * the service's blocking ChatModel (the verdict is a small synchronous
     * call and cannot reuse the streaming model). Unused while loop control
     * is not engaged.
     */
    private ChatModelBuilderProperties modelProperties;
}
