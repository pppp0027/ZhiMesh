package com.pppp.zhimesh.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.dto.ModelPlatformDto;
import com.pppp.zhimesh.platform.dto.ModelPlatformSearchReq;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.mapper.AiModelMapper;
import com.pppp.zhimesh.platform.mapper.ModelPlatformMapper;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ModelPlatformService extends ServiceImpl<ModelPlatformMapper, ModelPlatform> {

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private AiModelMapper aiModelMapper;

    public List<ModelPlatform> listAll() {
        return this.lambdaQuery().orderByAsc(ModelPlatform::getId).list();
    }

    public List<ModelPlatform> listEnabled() {
        return this.lambdaQuery()
                .eq(ModelPlatform::getIsEnable, true)
                .orderByAsc(ModelPlatform::getId)
                .list();
    }

    public Map<Long, ModelPlatform> mapById() {
        return listAll().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first));
    }

    public Page<ModelPlatformDto> search(ModelPlatformSearchReq searchReq, Integer currentPage, Integer pageSize) {
        LambdaQueryWrapper<ModelPlatform> lambdaQueryWrapper = new LambdaQueryWrapper<>();
        lambdaQueryWrapper.like(StringUtils.isNotBlank(searchReq.getName()), ModelPlatform::getName, searchReq.getName());
        lambdaQueryWrapper.like(StringUtils.isNotBlank(searchReq.getTitle()), ModelPlatform::getTitle, searchReq.getTitle());
        lambdaQueryWrapper.orderByDesc(ModelPlatform::getUpdateTime);
        Page<ModelPlatform> entityPage = baseMapper.selectPage(new Page<>(currentPage, pageSize), lambdaQueryWrapper);
        Page<ModelPlatformDto> dtoPage = new Page<>(entityPage.getCurrent(), entityPage.getSize(), entityPage.getTotal());
        dtoPage.setRecords(entityPage.getRecords().stream().map(ModelPlatformDto::fromEntity).toList());
        return dtoPage;
    }

    public ModelPlatform getByName(String name) {
        if (StringUtils.isBlank(name)) {
            return null;
        }
        LambdaQueryWrapper<ModelPlatform> lambdaQueryWrapper = Wrappers.lambdaQuery();
        lambdaQueryWrapper.eq(ModelPlatform::getName, name.strip());
        return baseMapper.selectOne(lambdaQueryWrapper);
    }

    public ModelPlatform getById(Long id) {
        if (id == null) {
            return null;
        }
        return baseMapper.selectById(id);
    }

    public ModelPlatformDto addOne(ModelPlatformDto dto) {
        requireAdmin();
        if (dto == null || StringUtils.isBlank(dto.getName())) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        String normalizedName = dto.getName().strip();
        ModelPlatform exist = this.getByName(normalizedName);
        if (exist != null) {
            throw new IllegalArgumentException("Model platform with name " + normalizedName + " already exists.");
        }
        ModelPlatform entity = new ModelPlatform();
        entity.setName(normalizedName);
        entity.setTitle(StringUtils.defaultString(dto.getTitle()).strip());
        entity.setBaseUrl(StringUtils.defaultString(dto.getBaseUrl()).strip());
        entity.setApiKey(GatewayApiKeyCipher.encrypt(dto.getApiKey()));
        entity.setIsEnable(dto.getIsEnable() == null ? Boolean.TRUE : dto.getIsEnable());
        entity.setIsProxyEnable(Boolean.TRUE.equals(dto.getIsProxyEnable()));
        entity.setConfig(dto.getConfig() != null ? dto.getConfig() : ModelPlatformConfig.defaultsForArgusGate());
        entity.setRemark(StringUtils.defaultString(dto.getRemark()));
        this.save(entity);
        events.publishEvent(new CacheChange(CacheChange.Kind.PLATFORM, entity.getId()));
        return ModelPlatformDto.fromEntity(this.getById(entity.getId()));
    }

    public ModelPlatformDto edit(ModelPlatformDto dto) {
        requireAdmin();
        if (dto == null || dto.getId() == null) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        ModelPlatform exist = this.getById(dto.getId());
        if (exist == null) {
            throw new IllegalArgumentException("Model platform with id " + dto.getId() + " does not exist.");
        }
        if (StringUtils.isNotBlank(dto.getName()) && !Objects.equals(exist.getName(), dto.getName().strip())) {
            throw new BaseException(ErrorEnum.A_PLATFORM_NAME_IMMUTABLE);
        }
        ModelPlatform patch = new ModelPlatform();
        patch.setId(exist.getId());
        patch.setName(exist.getName());
        patch.setTitle(dto.getTitle() != null ? dto.getTitle().strip() : exist.getTitle());
        patch.setBaseUrl(dto.getBaseUrl() != null ? dto.getBaseUrl().strip() : exist.getBaseUrl());
        // Preserve stored encrypted key when edit omits or leaves apiKey blank.
        if (StringUtils.isNotBlank(dto.getApiKey())) {
            patch.setApiKey(GatewayApiKeyCipher.encrypt(dto.getApiKey()));
        } else {
            patch.setApiKey(exist.getApiKey());
        }
        patch.setIsEnable(dto.getIsEnable() != null ? dto.getIsEnable() : exist.getIsEnable());
        patch.setIsProxyEnable(dto.getIsProxyEnable() != null ? dto.getIsProxyEnable() : exist.getIsProxyEnable());
        patch.setConfig(dto.getConfig() != null ? dto.getConfig() : exist.getEffectiveConfig());
        patch.setRemark(dto.getRemark() != null ? dto.getRemark() : exist.getRemark());
        this.updateById(patch);

        ModelPlatform updated = this.getById(exist.getId());
        events.publishEvent(new CacheChange(CacheChange.Kind.PLATFORM, updated.getId()));
        return ModelPlatformDto.fromEntity(updated);
    }

    public ModelPlatform getByIdOrThrow(Long id) {
        ModelPlatform exist = baseMapper.selectById(id);
        if (exist == null) {
            throw new BaseException(ErrorEnum.A_MODEL_NOT_FOUND);
        }
        return exist;
    }

    public void softDelete(Long id) {
        requireAdmin();
        ModelPlatform exist = getById(id);
        if (exist == null) {
            throw new BaseException(ErrorEnum.A_MODEL_NOT_FOUND);
        }
        long modelCount = ChainWrappers.lambdaQueryChain(aiModelMapper)
                .eq(AiModel::getPlatformId, exist.getId())
                .count();
        if (modelCount > 0) {
            throw new BaseException(ErrorEnum.A_PLATFORM_IN_USE, String.valueOf(modelCount));
        }
        baseMapper.deleteById(id);
        events.publishEvent(new CacheChange(CacheChange.Kind.PLATFORM, id));
    }

    /**
     * Idempotent migration helper for R5-G cutover: encrypts any legacy plaintext
     * {@code adi_model_platform.api_key} values with {@code enc:v1:} AES ciphertext.
     *
     * @return number of rows encrypted during this run
     */
    public int encryptUnencryptedApiKeys() {
        List<ModelPlatform> all = listAll();
        int migrated = 0;
        for (ModelPlatform platform : all) {
            String raw = platform.getApiKey();
            if (StringUtils.isBlank(raw) || GatewayApiKeyCipher.isEncrypted(raw)) {
                continue;
            }
            ModelPlatform patch = new ModelPlatform();
            patch.setId(platform.getId());
            patch.setApiKey(GatewayApiKeyCipher.encrypt(raw));
            baseMapper.updateById(patch);
            migrated++;
        }
        if (migrated > 0) {
            log.info("Encrypted {} legacy plaintext gateway API key(s) in adi_model_platform", migrated);
            events.publishEvent(new CacheChange(CacheChange.Kind.PLATFORM, CacheChange.FULL_REFRESH_ID));
        }
        return migrated;
    }

    private void requireAdmin() {
        if (ThreadContext.getCurrentUser() == null || !Boolean.TRUE.equals(ThreadContext.getCurrentUser().getIsAdmin())) {
            throw new BaseException(ErrorEnum.A_USER_NOT_AUTH);
        }
    }
}
