package com.pppp.zhimesh.platform.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.typehandler.ModelCapabilitiesTypeHandler;
import com.pppp.zhimesh.platform.typehandler.ModelPlatformConfigTypeHandler;
import com.pppp.zhimesh.platform.typehandler.UUIDTypeHandler;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.languagemodel.OpenAiEmbeddingModelService;
import com.pppp.zhimesh.platform.util.ZhiMeshPropertiesUtil;
import com.pppp.zhimesh.kernel.util.LocalDateTimeUtil;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pgvector.PGvector;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2.AllMiniLmL6V2EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15.BgeSmallZhV15EmbeddingModel;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.client.BufferingClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.client.RestTemplate;

import javax.sql.DataSource;
import java.util.UUID;

@Slf4j
@Configuration
public class BeanConfig {

    @Resource
    private ZhiMeshProperties adiProperties;

    @Bean
    public RestTemplate restTemplate() {
        log.info("Configuration:create restTemplate");
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        // 设置建立连接超时时间  毫秒
        requestFactory.setConnectTimeout(60000);
        // 设置读取数据超时时间  毫秒
        requestFactory.setReadTimeout(60000);
        RestTemplate restTemplate = new RestTemplate();
        // 注册LOG拦截器
//        restTemplate.setInterceptors(Lists.newArrayList(new LogClientHttpRequestInterceptor()));
        restTemplate.setRequestFactory(new BufferingClientHttpRequestFactory(requestFactory));

        return restTemplate;
    }

    @Bean
    @Primary
    public ObjectMapper objectMapper() {
        log.info("Configuration:create objectMapper");
        ObjectMapper objectMapper = new Jackson2ObjectMapperBuilder().createXmlMapper(false).build();
        objectMapper.registerModules(LocalDateTimeUtil.getSimpleModule(), new JavaTimeModule(), new Jdk8Module());
        //设置null值不参与序列化(字段不被显示)
        objectMapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        return objectMapper;
    }

    @Bean
    @Primary
    public SqlSessionFactory sqlSessionFactory(DataSource dataSource,
                                               ObjectProvider<MybatisTypeHandlerCustomizer> customizers)
            throws Exception {
        MybatisSqlSessionFactoryBean bean = new MybatisSqlSessionFactoryBean();
        bean.setDataSource(dataSource);
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
// Pagination plugin
        // 分页插件
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
        // 防止全表更新
        interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
// Dynamic table name
        // 动态表名
        DynamicTableNameInnerInterceptor dynamicTableNameInnerInterceptor = new DynamicTableNameInnerInterceptor();
        dynamicTableNameInnerInterceptor.setTableNameHandler(
                new EmbeddingTableNameHandler("adi_knowledge_base_embedding", "adi_character_memory_embedding", "adi_character_episodic_memory_embedding")
        );
        interceptor.addInnerInterceptor(dynamicTableNameInnerInterceptor);

        bean.setPlugins(interceptor);
        bean.setMapperLocations(
                new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml"));
        MybatisConfiguration configuration = bean.getConfiguration();
        if (null == configuration) {
            configuration = new MybatisConfiguration();
            bean.setConfiguration(configuration);
        }
        bean.getConfiguration().getTypeHandlerRegistry().register(PGvector.class, PostgresVectorTypeHandler.class);
        bean.getConfiguration().getTypeHandlerRegistry().register(UUID.class, UUIDTypeHandler.class);
        bean.getConfiguration().getTypeHandlerRegistry().register(ModelCapabilities.class, ModelCapabilitiesTypeHandler.class);
        bean.getConfiguration().getTypeHandlerRegistry().register(ModelPlatformConfig.class, ModelPlatformConfigTypeHandler.class);
        customizers.orderedStream().forEach(customizer ->
                customizer.customize(bean.getConfiguration().getTypeHandlerRegistry()));
        return bean.getObject();
    }

    /**
     * 初始化EmbeddingModel(单例),根据配置的embeddingModel选择不同的实现
     *
     * @return EmbeddingModel实例
     */
    @Bean
    @DependsOn("initializer")
    public EmbeddingModel initEmbeddingModel() {
        if (adiProperties.getEmbeddingModel().equals(ZhiMeshConstant.EmbeddingModel.ALL_MINILM_L6)) {
            return new AllMiniLmL6V2EmbeddingModel();
        }
        if (adiProperties.getEmbeddingModel().equalsIgnoreCase(ZhiMeshConstant.EmbeddingModel.BGE_SMALL_ZH_V15)) {
            return new BgeSmallZhV15EmbeddingModel();
        }
        ModelPlatformService modelPlatformService = SpringUtil.getBean(ModelPlatformService.class);
        AiModelService aiModelService = SpringUtil.getBean(AiModelService.class);
        AiModel aiModel = ZhiMeshPropertiesUtil.getEmbeddingModelByProperty(adiProperties);
        ModelPlatform platform = aiModel.getPlatformId() != null
                ? modelPlatformService.getById(aiModel.getPlatformId())
                : modelPlatformService.getByName(aiModel.getPlatform());
        if (platform == null || !Boolean.TRUE.equals(platform.getIsEnable())) {
            throw new RuntimeException("Embedding model gateway channel not found or disabled: " + adiProperties.getEmbeddingModel());
        }
        return new OpenAiEmbeddingModelService(aiModel, platform)
                .setProxyAddress(aiModelService.resolveProxyAddress())
                .buildModel();
    }

//    @Bean(name = "queryRouterRagService")
//    public RAGService queryRouterRagService() {
//        RAGService ragService = new RAGService("adi_advanced_rag_query_embedding", dataBaseUrl, dataBaseUserName, dataBasePassword);
//        ragService.init();
//        return ragService;
//    }

    @Bean(name = "beanValidator")
    public LocalValidatorFactoryBean validator() {
        return new LocalValidatorFactoryBean();
    }
}
