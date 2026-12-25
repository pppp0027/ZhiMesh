package com.pppp.zhimesh.common.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.dto.SysConfigDto;
import com.pppp.zhimesh.common.platform.dto.SysConfigEditDto;
import com.pppp.zhimesh.common.platform.dto.SysConfigSearchReq;
import com.pppp.zhimesh.common.platform.entity.SysConfig;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.file.AliyunOssFileHelper;
import com.pppp.zhimesh.common.platform.mapper.SysConfigMapper;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import com.pppp.zhimesh.common.platform.vo.RequestRateLimit;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class SysConfigService extends ServiceImpl<SysConfigMapper, SysConfig> {

    @Resource
    private ApplicationEventPublisher events;

    @Resource
    private AliyunOssFileHelper aliyunOssFileHelper;

    public synchronized void loadAndCache() {
        Map<String, String> snapshot = new ConcurrentHashMap<>();
        this.lambdaQuery().list().forEach(item -> snapshot.put(item.getName(), item.getValue()));
        RequestRateLimit text = JsonUtil.fromJson(
                snapshot.get(ZhiMeshConstant.SysConfigKey.REQUEST_TEXT_RATE_LIMIT), RequestRateLimit.class);
        RequestRateLimit image = JsonUtil.fromJson(
                snapshot.get(ZhiMeshConstant.SysConfigKey.REQUEST_IMAGE_RATE_LIMIT), RequestRateLimit.class);
        text.setType(RequestRateLimit.TYPE_TEXT);
        image.setType(RequestRateLimit.TYPE_IMAGE);
        LocalCache.TEXT_RATE_LIMIT_CONFIG = text;
        LocalCache.IMAGE_RATE_LIMIT_CONFIG = image;
        LocalCache.CONFIGS = snapshot;
        aliyunOssFileHelper.reload();
    }

    public int edit(SysConfigEditDto sysConfigDto) {
        LambdaQueryWrapper<SysConfig> lambdaQueryWrapper = new LambdaQueryWrapper<>();
        lambdaQueryWrapper.eq(SysConfig::getName, sysConfigDto.getName());
        SysConfig existOne = baseMapper.selectOne(lambdaQueryWrapper);
        if (null == existOne) {
            throw new BaseException(ErrorEnum.A_DATA_NOT_FOUND);
        }
        SysConfig updateOne = new SysConfig();
        updateOne.setId(existOne.getId());
        updateOne.setValue(sysConfigDto.getValue());
        int ret = baseMapper.updateById(updateOne);

        events.publishEvent(new CacheChange(CacheChange.Kind.CONFIG, existOne.getId()));
        return ret;
    }

    public boolean softDelete(Long id) {
        int ret = baseMapper.deleteById(id);

        events.publishEvent(new CacheChange(CacheChange.Kind.CONFIG, id));
        return ret > 0;
    }

    public int getCharacterMaxNum() {
        String maxNum = LocalCache.CONFIGS.get(ZhiMeshConstant.SysConfigKey.CHARACTER_MAX_NUM);
        return Integer.parseInt(maxNum);
    }

    public static String getByKey(String key) {
        return LocalCache.CONFIGS.get(key);
    }

    public static Integer getIntByKey(String key, int defaultValue) {
        String val = LocalCache.CONFIGS.get(key);
        if (null != val) {
            return Integer.parseInt(val);
        }
        return defaultValue;
    }


    public Page<SysConfigDto> search(SysConfigSearchReq searchReq, Integer currentPage, Integer pageSize) {
        LambdaQueryWrapper<SysConfig> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.isNotBlank(searchReq.getKeyword())) {
            wrapper.like(SysConfig::getName, searchReq.getKeyword());
        }
        if (CollectionUtils.isNotEmpty(searchReq.getNames())) {
            wrapper.in(SysConfig::getName, searchReq.getNames());
        }
        Page<SysConfig> page = baseMapper.selectPage(new Page<>(currentPage, pageSize), wrapper);
        Page<SysConfigDto> result = new Page<>();
        return MPPageUtil.convertToPage(page, result, SysConfigDto.class);
    }

}
