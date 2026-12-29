package com.pppp.zhimesh.common.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.platform.dto.AiModelDto;
import com.pppp.zhimesh.common.platform.dto.AiModelSearchReq;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.mapper.AiModelMapper;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class AiModelService extends ServiceImpl<AiModelMapper, AiModel> {

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private ModelPlatformService modelPlatformService;

    @Resource
    private ZhiMeshProperties adiProperties;

    @Resource
    private ObjectProvider<ModelCatalogRefreshHook> refreshHooks;

    private List<AiModel> lastLoadedModels = List.of();
    private Map<String, ModelPlatform> lastLoadedPlatforms;

    public void catalogChanged(long id) {
        events.publishEvent(new CacheChange(CacheChange.Kind.MODEL, id));
    }

    public void refreshCatalog() {
        catalogChanged(CacheChange.FULL_REFRESH_ID);
    }

    public synchronized void init() {
        log.info("Initializing AI model...");
        List<AiModel> aiModels = ChainWrappers.lambdaQueryChain(baseMapper).list();
        Map<String, ModelPlatform> nameToPlatform = modelPlatformService.listAll().stream()
                .collect(Collectors.toMap(ModelPlatform::getName, Function.identity(), (first, other) -> first));
        List<AiModel> enabled = aiModels.stream()
                .filter(model -> Boolean.TRUE.equals(model.getIsEnable())
                        && nameToPlatform.containsKey(model.getPlatform()))
                .toList();
        if (enabled.equals(lastLoadedModels) && nameToPlatform.equals(lastLoadedPlatforms)) {
            return;
        }
        InetSocketAddress proxyAddress = resolveProxyAddress();
        long enabledPlatformCount = enabled.stream().map(AiModel::getPlatform).distinct().count();
        log.info("Loaded {} enabled AI models across {} configured platforms", enabled.size(), enabledPlatformCount);
        refreshHooks.orderedStream().forEach(hook -> hook.onModelsLoaded(enabled, nameToPlatform, proxyAddress));
        lastLoadedModels = enabled;
        lastLoadedPlatforms = nameToPlatform;
    }

    private InetSocketAddress resolveProxyAddress() {
        ZhiMeshProperties.Proxy proxy = adiProperties == null ? null : adiProperties.getProxy();
        if (proxy != null && proxy.isEnable() && StringUtils.isNotBlank(proxy.getHost()) && proxy.getHttpPort() > 0) {
            log.info("Global HTTP proxy configured for platforms that explicitly enable proxy routing");
            return new InetSocketAddress(proxy.getHost(), proxy.getHttpPort());
        }
        if (proxy != null && proxy.isEnable()) {
            log.warn("Global HTTP proxy is enabled but host or port is invalid; platforms that require a proxy will fail their health check instead of falling back to direct routing");
        }
        return null;
    }

    public List<AiModel> listBy(String platform, String type) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatform, platform)
                .eq(AiModel::getType, type)
                
                .list();
    }

    public List<AiModel> listByPlatform(String platform) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatform, platform)
                .list();
    }

    public AiModel getByPlatformAndName(String platform, String modelName) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatform, platform)
                .eq(AiModel::getName, modelName)
                .one();
    }

    public List<AiModel> listEnabledByType(String type) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getType, type)
                .eq(AiModel::getIsEnable, true)
                
                .list();
    }

    public AiModel getByName(String modelName) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getName, modelName)
                
                .one();
    }

    public AiModel getByNameOrThrow(String modelName) {
        AiModel aiModel = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getName, modelName)
                
                .one();
        if (null == aiModel) {
            throw new BaseException(ErrorEnum.A_MODEL_NOT_FOUND);
        }
        return aiModel;
    }

    public Long getIdByName(String modelName) {
        AiModel aiModel = this.getByName(modelName);
        return null == aiModel ? 0L : aiModel.getId();
    }

    public AiModel getByIdOrThrow(Long id) {
        AiModel existModel = baseMapper.selectById(id);
        if (null == existModel) {
            throw new BaseException(ErrorEnum.A_MODEL_NOT_FOUND);
        }
        return existModel;
    }

    public Page<AiModelDto> search(AiModelSearchReq aiModelSearchReq, Integer currentPage, Integer pageSize) {
        LambdaQueryWrapper<AiModel> lambdaQueryWrapper = new LambdaQueryWrapper<>();
        if (StringUtils.isNotBlank(aiModelSearchReq.getPlatform())) {
            lambdaQueryWrapper.eq(AiModel::getPlatform, aiModelSearchReq.getPlatform());
        }
        if (StringUtils.isNotBlank(aiModelSearchReq.getType())) {
            lambdaQueryWrapper.eq(AiModel::getType, aiModelSearchReq.getType());
        }
        if (null != aiModelSearchReq.getIsEnable()) {
            lambdaQueryWrapper.eq(AiModel::getIsEnable, aiModelSearchReq.getIsEnable());
        }
        lambdaQueryWrapper.orderByDesc(AiModel::getUpdateTime);
        Page<AiModel> aiModelPage = baseMapper.selectPage(new Page<>(currentPage, pageSize), lambdaQueryWrapper);
        return MPPageUtil.convertToPage(aiModelPage, new Page<>(), AiModelDto.class);
    }

    public void disable(Long id) {
        getByIdOrThrow(id);
        AiModel model = new AiModel();
        model.setId(id);
        model.setIsEnable(false);
        baseMapper.updateById(model);
        catalogChanged(id);
    }

    public void enable(Long id) {
        getByIdOrThrow(id);
        AiModel model = new AiModel();
        model.setId(id);
        model.setIsEnable(true);
        baseMapper.updateById(model);
        catalogChanged(id);
    }

    public List<AiModelDto> listEnable() {
        List<AiModel> aiModels = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getIsEnable, true)
                
                .list();
        return MPPageUtil.convertToList(aiModels, AiModelDto.class);
    }

    public AiModelDto addOne(AiModelDto aiModelDto) {
        Long count = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getName, aiModelDto.getName())
                .eq(AiModel::getPlatform, aiModelDto.getPlatform())
                
                .count();
        if (count > 0) {
            throw new BaseException(ErrorEnum.A_MODEL_ALREADY_EXIST);
        }
        AiModel aiModel = new AiModel();
        aiModelDto.setName(aiModelDto.getName().strip());
        aiModelDto.setTitle(aiModelDto.getTitle().strip());
        BeanUtils.copyProperties(aiModelDto, aiModel);
        baseMapper.insert(aiModel);

        AiModelDto result = new AiModelDto();
        BeanUtils.copyProperties(aiModel, result);

        catalogChanged(aiModel.getId());

        return result;
    }

    public void edit(AiModelDto aiModelDto) {
// Add null check to prevent NPE when calling strip() during partial update (null fields)
        // 增加非空判断，防止部分更新（字段为null）时调用 strip() 报空指针异常
        if (StringUtils.isNotBlank(aiModelDto.getName())) {
            aiModelDto.setName(aiModelDto.getName().strip());
        }
        if (StringUtils.isNotBlank(aiModelDto.getTitle())) {
            aiModelDto.setTitle(aiModelDto.getTitle().strip());
        }

        getByIdOrThrow(aiModelDto.getId());

        AiModel aiModel = new AiModel();
// Copy properties, null values are also copied
        // 复制属性，null 值也会被复制，但 MyBatis-Plus updateById 默认策略通常忽略 null 值（SELECTIVE）
// Thus achieving the effect of updating only the isFree field
        // 从而实现只更新 isFree 字段的效果
        BeanUtils.copyProperties(aiModelDto, aiModel, "createTime", "updateTime");
        baseMapper.updateById(aiModel);

        catalogChanged(aiModelDto.getId());
    }

    public void softDelete(Long id) {
        getByIdOrThrow(id);
        baseMapper.deleteById(id);
        catalogChanged(id);
    }
}
