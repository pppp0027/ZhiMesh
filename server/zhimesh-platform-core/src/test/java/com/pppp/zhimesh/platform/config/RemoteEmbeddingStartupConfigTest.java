package com.pppp.zhimesh.platform.config;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.config.embeddingstore.PgVectorEmbeddingStoreConfig;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.util.LocalCache;
import com.pppp.zhimesh.platform.util.SpringUtil;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.DependsOn;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guards against Spring bean startup ordering bugs when a remote gateway embedding model
 * (e.g. {@code argusgate:text-embedding-3-small}) is configured across core, knowledge, and worker.
 */
class RemoteEmbeddingStartupConfigTest {

    private static final long TEST_MODEL_ID = 9_900_001L;

    private ApplicationContext previousContext;
    private AiModel previousModel;

    @BeforeEach
    void captureState() {
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        previousModel = LocalCache.MODEL_ID_TO_OBJ.get(TEST_MODEL_ID);
    }

    @AfterEach
    void restoreState() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        if (previousModel != null) {
            LocalCache.MODEL_ID_TO_OBJ.put(TEST_MODEL_ID, previousModel);
        } else {
            LocalCache.MODEL_ID_TO_OBJ.remove(TEST_MODEL_ID);
        }
    }

    @Test
    void initEmbeddingModelDoesNotDependOnSpringUtilDuringBeanCreation() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", null);

        AiModel embeddingModel = new AiModel();
        embeddingModel.setId(TEST_MODEL_ID);
        embeddingModel.setPlatformId(901L);
        embeddingModel.setPlatform("argusgate");
        embeddingModel.setName("text-embedding-3-small");
        embeddingModel.setType(ZhiMeshConstant.ModelType.EMBEDDING);
        embeddingModel.setIsEnable(true);
        embeddingModel.setSpec(JsonNodeFactory.instance.objectNode().put("dimension", 1536));
        LocalCache.MODEL_ID_TO_OBJ.put(TEST_MODEL_ID, embeddingModel);

        ModelPlatform platform = new ModelPlatform();
        platform.setId(901L);
        platform.setName("argusgate");
        platform.setBaseUrl("http://argusgate:8080/v1");
        platform.setApiKey("test-gateway-key");
        platform.setIsEnable(true);

        ModelPlatformService platformService = mock(ModelPlatformService.class);
        AiModelService aiModelService = mock(AiModelService.class);
        when(platformService.getById(901L)).thenReturn(platform);
        when(aiModelService.resolveProxyAddress()).thenReturn(null);

        ZhiMeshProperties props = new ZhiMeshProperties();
        props.setEmbeddingModel("argusgate:text-embedding-3-small");

        BeanConfig beanConfig = new BeanConfig();
        ReflectionTestUtils.setField(beanConfig, "adiProperties", props);

        EmbeddingModel created = beanConfig.initEmbeddingModel(platformService, aiModelService);

        assertNotNull(created);
        verify(platformService).getById(901L);
        verify(aiModelService).resolveProxyAddress();
    }

    @Test
    void embeddingAndPgVectorBeansWaitForInitializer() throws NoSuchMethodException {
        assertDependsOnInitializer(BeanConfig.class.getMethod(
                "initEmbeddingModel", ModelPlatformService.class, AiModelService.class));
        assertDependsOnInitializer(PgVectorEmbeddingStoreConfig.class.getMethod("initKbEmbeddingStore"));
        assertDependsOnInitializer(PgVectorEmbeddingStoreConfig.class.getMethod("initSemanticEmbeddingStore"));
        assertDependsOnInitializer(PgVectorEmbeddingStoreConfig.class.getMethod("initEpisodicEmbeddingStore"));
    }

    private static void assertDependsOnInitializer(Method method) {
        DependsOn dependsOn = method.getAnnotation(DependsOn.class);
        assertNotNull(dependsOn, () -> method.getName() + " must declare @DependsOn(\"initializer\")");
        assertTrue(Arrays.asList(dependsOn.value()).contains("initializer"),
                () -> method.getName() + " @DependsOn must include initializer");
    }
}
