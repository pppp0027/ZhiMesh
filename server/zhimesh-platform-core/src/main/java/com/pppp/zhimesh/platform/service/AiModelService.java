package com.pppp.zhimesh.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.dto.AiModelDto;
import com.pppp.zhimesh.platform.dto.AiModelSearchReq;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.mapper.AiModelMapper;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.util.MPPageUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
        List<ModelPlatform> allPlatforms = modelPlatformService.listAll();
        Map<Long, ModelPlatform> enabledPlatformsById = allPlatforms.stream()
                .filter(p -> Boolean.TRUE.equals(p.getIsEnable()))
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first, LinkedHashMap::new));
        Map<String, ModelPlatform> enabledPlatformsByName = enabledPlatformsById.values().stream()
                .collect(Collectors.toMap(ModelPlatform::getName, Function.identity(), (first, other) -> first, LinkedHashMap::new));

        List<AiModel> aiModels = ChainWrappers.lambdaQueryChain(baseMapper)
                .orderByAsc(AiModel::getSortOrder)
                .orderByAsc(AiModel::getId)
                .list();

        List<AiModel> enabled = aiModels.stream()
                .filter(model -> Boolean.TRUE.equals(model.getIsEnable())
                        && model.getPlatformId() != null
                        && enabledPlatformsById.containsKey(model.getPlatformId()))
                .peek(model -> model.setPlatform(enabledPlatformsById.get(model.getPlatformId()).getName()))
                .toList();

        if (enabled.equals(lastLoadedModels) && enabledPlatformsByName.equals(lastLoadedPlatforms)) {
            return;
        }
        InetSocketAddress proxyAddress = resolveProxyAddress();
        long enabledPlatformCount = enabled.stream().map(AiModel::getPlatformId).distinct().count();
        log.info("Loaded {} enabled AI models across {} enabled gateway channel(s)", enabled.size(), enabledPlatformCount);
        refreshHooks.orderedStream().forEach(hook -> hook.onModelsLoaded(enabled, enabledPlatformsByName, proxyAddress));
        lastLoadedModels = enabled;
        lastLoadedPlatforms = enabledPlatformsByName;
    }

    public InetSocketAddress resolveProxyAddress() {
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

    public List<AiModel> listByPlatformId(Long platformId) {
        if (platformId == null) {
            return List.of();
        }
        List<AiModel> models = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatformId, platformId)
                .orderByAsc(AiModel::getSortOrder)
                .orderByAsc(AiModel::getId)
                .list();
        return hydratePlatformNames(models);
    }

    public List<AiModel> listBy(String platformName, String type) {
        ModelPlatform platform = modelPlatformService.getByName(platformName);
        if (platform == null) {
            return List.of();
        }
        List<AiModel> models = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatformId, platform.getId())
                .eq(AiModel::getType, type)
                .orderByAsc(AiModel::getSortOrder)
                .orderByAsc(AiModel::getId)
                .list();
        models.forEach(item -> item.setPlatform(platform.getName()));
        return models;
    }

    public List<AiModel> listByPlatform(String platformName) {
        ModelPlatform platform = modelPlatformService.getByName(platformName);
        if (platform == null) {
            return List.of();
        }
        return listByPlatformId(platform.getId());
    }

    public AiModel getByPlatformAndName(String platformName, String modelName) {
        ModelPlatform platform = modelPlatformService.getByName(platformName);
        if (platform == null) {
            return null;
        }
        AiModel model = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatformId, platform.getId())
                .eq(AiModel::getName, modelName)
                .one();
        if (model != null) {
            model.setPlatform(platform.getName());
        }
        return model;
    }

    public List<AiModel> listEnabledByType(String type) {
        Map<Long, ModelPlatform> enabledPlatforms = modelPlatformService.listEnabled().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first));
        if (enabledPlatforms.isEmpty()) {
            return List.of();
        }
        List<AiModel> models = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getType, type)
                .eq(AiModel::getIsEnable, true)
                .in(AiModel::getPlatformId, enabledPlatforms.keySet())
                .orderByAsc(AiModel::getSortOrder)
                .orderByAsc(AiModel::getId)
                .list();
        models.forEach(item -> {
            ModelPlatform platform = enabledPlatforms.get(item.getPlatformId());
            if (platform != null) {
                item.setPlatform(platform.getName());
            }
        });
        return models;
    }

    public AiModel getByName(String modelName) {
        AiModel model = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getName, modelName)
                .orderByAsc(AiModel::getSortOrder)
                .orderByAsc(AiModel::getId)
                .last("LIMIT 1")
                .one();
        return hydratePlatformName(model);
    }

    public AiModel getByNameOrThrow(String modelName) {
        AiModel aiModel = getByName(modelName);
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
        return hydratePlatformName(existModel);
    }

    public Page<AiModelDto> search(AiModelSearchReq aiModelSearchReq, Integer currentPage, Integer pageSize) {
        LambdaQueryWrapper<AiModel> lambdaQueryWrapper = new LambdaQueryWrapper<>();
        Long filterPlatformId = aiModelSearchReq.getPlatformId();
        if (filterPlatformId == null && StringUtils.isNotBlank(aiModelSearchReq.getPlatform())) {
            ModelPlatform matched = modelPlatformService.getByName(aiModelSearchReq.getPlatform());
            if (matched == null) {
                return new Page<>(currentPage, pageSize, 0);
            }
            filterPlatformId = matched.getId();
        }
        if (filterPlatformId != null) {
            lambdaQueryWrapper.eq(AiModel::getPlatformId, filterPlatformId);
        }
        if (StringUtils.isNotBlank(aiModelSearchReq.getType())) {
            lambdaQueryWrapper.eq(AiModel::getType, aiModelSearchReq.getType());
        }
        if (null != aiModelSearchReq.getIsEnable()) {
            lambdaQueryWrapper.eq(AiModel::getIsEnable, aiModelSearchReq.getIsEnable());
        }
        if (StringUtils.isNotBlank(aiModelSearchReq.getSource())) {
            lambdaQueryWrapper.eq(AiModel::getSource, aiModelSearchReq.getSource());
        }
        lambdaQueryWrapper.orderByAsc(AiModel::getSortOrder).orderByDesc(AiModel::getUpdateTime);
        Page<AiModel> aiModelPage = baseMapper.selectPage(new Page<>(currentPage, pageSize), lambdaQueryWrapper);
        hydratePlatformNames(aiModelPage.getRecords());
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
        Map<Long, ModelPlatform> enabledPlatforms = modelPlatformService.listEnabled().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first));
        if (enabledPlatforms.isEmpty()) {
            return List.of();
        }
        List<AiModel> aiModels = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getIsEnable, true)
                .in(AiModel::getPlatformId, enabledPlatforms.keySet())
                .orderByAsc(AiModel::getSortOrder)
                .orderByAsc(AiModel::getId)
                .list();
        aiModels.forEach(item -> item.setPlatform(enabledPlatforms.get(item.getPlatformId()).getName()));
        return MPPageUtil.convertToList(aiModels, AiModelDto.class);
    }

    public AiModelDto addOne(AiModelDto aiModelDto) {
        ModelPlatform platform = resolvePlatformOrThrow(aiModelDto.getPlatformId(), aiModelDto.getPlatform());
        String normalizedName = aiModelDto.getName().strip();
        Long count = ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(AiModel::getPlatformId, platform.getId())
                .eq(AiModel::getName, normalizedName)
                .count();
        if (count > 0) {
            throw new BaseException(ErrorEnum.A_MODEL_ALREADY_EXIST);
        }

        AiModel aiModel = new AiModel();
        BeanUtils.copyProperties(aiModelDto, aiModel);
        aiModel.setPlatformId(platform.getId());
        aiModel.setPlatform(platform.getName());
        aiModel.setName(normalizedName);
        aiModel.setTitle(StringUtils.isNotBlank(aiModelDto.getTitle())
                ? aiModelDto.getTitle().strip()
                : normalizedName);
        aiModel.setType(StringUtils.isNotBlank(aiModelDto.getType())
                ? aiModelDto.getType().strip()
                : ZhiMeshConstant.ModelType.CHAT);
        aiModel.setCapabilities(validateCapabilities(aiModelDto.getCapabilities(), aiModel.getType()));
        aiModel.setSpec(aiModelDto.getSpec() != null ? aiModelDto.getSpec() : JsonNodeFactory.instance.objectNode());
        aiModel.setSource(StringUtils.isNotBlank(aiModelDto.getSource())
                ? aiModelDto.getSource().strip()
                : ZhiMeshConstant.ModelSource.MANUAL);
        aiModel.setIsFree(Boolean.TRUE.equals(aiModelDto.getIsFree()));
        aiModel.setIsEnable(Boolean.TRUE.equals(aiModelDto.getIsEnable()));
        aiModel.setSortOrder(aiModelDto.getSortOrder() == null ? 0 : aiModelDto.getSortOrder());
        aiModel.setRemark(StringUtils.defaultString(aiModelDto.getRemark()));
        baseMapper.insert(aiModel);

        AiModelDto result = new AiModelDto();
        BeanUtils.copyProperties(aiModel, result);
        catalogChanged(aiModel.getId());
        return result;
    }

    public void edit(AiModelDto aiModelDto) {
        AiModel existing = getByIdOrThrow(aiModelDto.getId());
        AiModel patch = new AiModel();
        patch.setId(existing.getId());

        if (aiModelDto.getPlatformId() != null || StringUtils.isNotBlank(aiModelDto.getPlatform())) {
            ModelPlatform platform = resolvePlatformOrThrow(aiModelDto.getPlatformId(), aiModelDto.getPlatform());
            patch.setPlatformId(platform.getId());
        }
        if (StringUtils.isNotBlank(aiModelDto.getName())) {
            patch.setName(aiModelDto.getName().strip());
        }
        if (aiModelDto.getTitle() != null) {
            patch.setTitle(aiModelDto.getTitle().strip());
        }
        String effectiveType = StringUtils.isNotBlank(aiModelDto.getType())
                ? aiModelDto.getType().strip()
                : existing.getType();
        if (StringUtils.isNotBlank(aiModelDto.getType())) {
            patch.setType(effectiveType);
        }
        if (aiModelDto.getCapabilities() != null) {
            patch.setCapabilities(validateCapabilities(aiModelDto.getCapabilities(), effectiveType));
        }
        if (aiModelDto.getSpec() != null) {
            patch.setSpec(aiModelDto.getSpec());
        }
        if (StringUtils.isNotBlank(aiModelDto.getSource())) {
            patch.setSource(aiModelDto.getSource().strip());
        }
        if (aiModelDto.getIsEnable() != null) {
            patch.setIsEnable(aiModelDto.getIsEnable());
        }
        if (aiModelDto.getIsFree() != null) {
            patch.setIsFree(aiModelDto.getIsFree());
        }
        if (aiModelDto.getSortOrder() != null) {
            patch.setSortOrder(aiModelDto.getSortOrder());
        }
        if (aiModelDto.getRemark() != null) {
            patch.setRemark(aiModelDto.getRemark());
        }

        // Check uniqueness if platformId or name changed.
        Long targetPlatformId = patch.getPlatformId() != null ? patch.getPlatformId() : existing.getPlatformId();
        String targetName = patch.getName() != null ? patch.getName() : existing.getName();
        if (!Objects.equals(targetPlatformId, existing.getPlatformId())
                || !Objects.equals(targetName, existing.getName())) {
            Long dup = ChainWrappers.lambdaQueryChain(baseMapper)
                    .eq(AiModel::getPlatformId, targetPlatformId)
                    .eq(AiModel::getName, targetName)
                    .ne(AiModel::getId, existing.getId())
                    .count();
            if (dup > 0) {
                throw new BaseException(ErrorEnum.A_MODEL_ALREADY_EXIST);
            }
        }

        baseMapper.updateById(patch);
        catalogChanged(aiModelDto.getId());
    }

    public void softDelete(Long id) {
        getByIdOrThrow(id);
        baseMapper.deleteById(id);
        catalogChanged(id);
    }

    public AiModel hydratePlatformName(AiModel model) {
        if (model == null || model.getPlatformId() == null) {
            return model;
        }
        ModelPlatform platform = modelPlatformService.getById(model.getPlatformId());
        if (platform != null) {
            model.setPlatform(platform.getName());
        }
        return model;
    }

    public List<AiModel> hydratePlatformNames(List<AiModel> models) {
        if (models == null || models.isEmpty()) {
            return models;
        }
        Map<Long, ModelPlatform> byId = modelPlatformService.mapById();
        for (AiModel model : models) {
            if (model.getPlatformId() != null) {
                ModelPlatform p = byId.get(model.getPlatformId());
                if (p != null) {
                    model.setPlatform(p.getName());
                }
            }
        }
        return models;
    }

    private ModelPlatform resolvePlatformOrThrow(Long platformId, String platformName) {
        ModelPlatform platform = null;
        if (platformId != null) {
            platform = modelPlatformService.getById(platformId);
        } else if (StringUtils.isNotBlank(platformName)) {
            platform = modelPlatformService.getByName(platformName);
        }
        if (platform == null) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        return platform;
    }

    private ModelCapabilities validateCapabilities(ModelCapabilities capabilities, String modelType) {
        ModelCapabilities effective = capabilities != null
                ? capabilities
                : ModelCapabilities.defaultsForType(modelType);
        try {
            return effective.normalizedAndValidated();
        } catch (IllegalArgumentException e) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
    }
}
