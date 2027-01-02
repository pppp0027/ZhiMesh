package com.pppp.zhimesh.common.platform.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.kernel.enums.UserStatusEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.AesUtil;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemCleanupService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseApiKeyService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseAuthorizationService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseLifecycleService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseQueryService;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseStatisticService;
import com.pppp.zhimesh.knowledge.kb.LocalKnowledgeWritePort;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Locale;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_API_KEY_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 知识库 ext key 的三级归属规则：生成/明文查看走 MANAGE（个人库主、团队 OWNER、
 * 管理员）；validateApiKey 保持以创建者身份执行的既有权衡（文档化行为）。
 */
class ExtApiServiceTeamKbTest {

    // AesUtil 的 key 同时充当 CBC IV，必须恰为 16 字节
    private static final String AES_KEY = "0123456789abcdef";

    private ExtApiService service;
    private KnowledgeBaseMapper knowledgeBaseMapper;
    private KnowledgeBaseAccessService accessService;
    private UserService userService;

    private User teamOwner;
    private User contributor;
    private User admin;
    private KnowledgeBase teamKb;
    private User creator;
    private ApplicationContext previousContext;
    private String previousAesKey;

    @BeforeAll
    static void initializeLambdaColumnCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        assistant.setCurrentNamespace(KnowledgeBase.class.getName());
        TableInfoHelper.initTableInfo(assistant, KnowledgeBase.class);
    }

    @BeforeEach
    void setUp() {
        service = new ExtApiService();
        knowledgeBaseMapper = mock(KnowledgeBaseMapper.class);
        accessService = mock(KnowledgeBaseAccessService.class);
        userService = mock(UserService.class);
        KnowledgeBaseAuthorizationService authorizationService =
                new KnowledgeBaseAuthorizationService(knowledgeBaseMapper, accessService);
        KnowledgeBaseApiKeyService apiKeyService =
                new KnowledgeBaseApiKeyService(knowledgeBaseMapper, authorizationService);
        ReflectionTestUtils.setField(service, "knowledgeWritePort",
                new LocalKnowledgeWritePort(
                        mock(KnowledgeBaseLifecycleService.class),
                        authorizationService,
                        mock(KnowledgeBaseQueryService.class),
                        mock(KnowledgeBaseStatisticService.class),
                        apiKeyService,
                        mock(KnowledgeBaseItemService.class),
                        mock(KnowledgeBaseItemCleanupService.class)));
        ReflectionTestUtils.setField(service, "userService", userService);

        teamOwner = user(1L);
        contributor = user(2L);
        admin = user(9L);
        admin.setIsAdmin(true);
        ThreadContext.setCurrentUser(teamOwner);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        previousAesKey = AesUtil.AES_KEY;
        AesUtil.AES_KEY = AES_KEY;
        ApplicationContext ctx = mock(ApplicationContext.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(ctx.getBean(MessageSource.class)).thenReturn(messageSource);
        when(messageSource.getMessage(anyString(), isNull(), any(Locale.class))).thenReturn("stub-message");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", ctx);

        teamKb = new KnowledgeBase();
        teamKb.setId(100L);
        teamKb.setUuid("kb-team");
        teamKb.setOwnerType("TEAM");
        teamKb.setTeamId(10L);
        teamKb.setOwnerId(3L);
        when(knowledgeBaseMapper.selectOne(any())).thenReturn(teamKb);

        // 团队库由某成员创建（owner_* 记录创建者）
        creator = user(3L);
        creator.setUserStatus(UserStatusEnum.NORMAL);
        when(userService.getById(3L)).thenReturn(creator);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
        AesUtil.AES_KEY = previousAesKey;
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    private User user(Long id) {
        User user = new User();
        user.setId(id);
        user.setUuid("user-uuid-" + id);
        user.setIsAdmin(false);
        user.setLocale("zh-CN");
        return user;
    }

    // ========== 生成 / 明文查看：MANAGE 门控 ==========

    @Test
    void teamOwnerMayRevealKey() {
        teamKb.setApiKey(AesUtil.encrypt("ext-some-long-key-value"));
        when(accessService.canManage(teamOwner, teamKb)).thenReturn(true);

        var resp = service.revealApiKey("knowledge", "kb-team");

        assertEquals("ext-some-long-key-value", resp.getRawKey());
    }

    @Test
    void contributorCannotRevealTeamKey() {
        ThreadContext.setCurrentUser(contributor);
        teamKb.setApiKey(AesUtil.encrypt("ext-some-long-key-value"));
        when(accessService.canManage(contributor, teamKb)).thenReturn(false);

        BaseException e = assertThrows(BaseException.class,
                () -> service.revealApiKey("knowledge", "kb-team"));
        assertEquals(A_USER_NOT_AUTH.getCode(), e.getCode());
    }

    @Test
    void adminBypassesTierRuleForKeyManagement() {
        ThreadContext.setCurrentUser(admin);
        teamKb.setApiKey(AesUtil.encrypt("ext-some-long-key-value"));

        var resp = service.revealApiKey("knowledge", "kb-team");

        assertEquals("ext-some-long-key-value", resp.getRawKey());
    }

    @Test
    void missingKeyIsReportedAfterPrivilegeCheck() {
        teamKb.setApiKey(null);
        when(accessService.canManage(teamOwner, teamKb)).thenReturn(true);

        BaseException e = assertThrows(BaseException.class,
                () -> service.revealApiKey("knowledge", "kb-team"));
        assertEquals(A_API_KEY_NOT_FOUND.getCode(), e.getCode());
    }

    // ========== validateApiKey：保持创建者身份（文档化权衡） ==========

    @Test
    void validateApiKeyStillExecutesWithCreatorIdentity() {
        String rawKey = "ext-team-kb-key-value";
        teamKb.setApiKey(AesUtil.encrypt(rawKey));

        var result = service.validateApiKey(rawKey, "knowledge");

        assertEquals("kb-team", result.entityUuid());
        assertEquals(creator.getId(), result.ownerUser().getId());
    }
}
