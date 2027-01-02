package com.pppp.zhimesh.platform.service;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.file.AliyunOssFileHelper;
import com.pppp.zhimesh.platform.file.AliyunOssFileOperator;
import com.pppp.zhimesh.platform.file.LocalFileOperator;

import com.pppp.zhimesh.kernel.util.AesUtil;
import com.pppp.zhimesh.platform.entity.SysConfig;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.util.Locale;

@Slf4j
@Service
public class Initializer {

    @Value("${local.images}")
    private String imagePath;
    @Value("${local.tmp-images}")
    private String tmpImagePath;
    @Value("${local.thumbnails}")
    private String thumbnailsPath;
    @Value("${local.files}")
    private String filePath;
    @Resource
    private ZhiMeshProperties adiProperties;
    @Resource
    private AiModelService aiModelService;
    @Resource
    private SysConfigService sysConfigService;
    @Resource
    private AliyunOssFileHelper aliyunOssFileHelper;

    /**
     * 应用初始化
     */
    @PostConstruct
    public void init() {
        // Initialize AES key first so model platform decryption and file operator setup work on startup.
        if (adiProperties != null && adiProperties.getEncrypt() != null) {
            AesUtil.AES_KEY = adiProperties.getEncrypt().getAesKey();
        }
        sysConfigService.loadAndCache();
        initDefaultLocale();
        aiModelService.init();
        checkAndInitFileOperator();
    }

    /**
     * Initialize default locale if not exists.
     * Detect from system locale: zh-CN for Chinese, en-US otherwise.
     */
    private void initDefaultLocale() {
        String key = ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE;
        String existing = SysConfigService.getByKey(key);
        if (existing != null) {
            return;
        }
        Locale sysLocale = Locale.getDefault();
        String defaultLocale = Locale.CHINA.getLanguage().equals(sysLocale.getLanguage()) ? "zh-CN" : "en-US";
        log.info("Default locale not found in config, initializing with: {}", defaultLocale);
        SysConfig config = new SysConfig();
        config.setName(key);
        config.setValue(defaultLocale);
        try {
            sysConfigService.save(config);
            sysConfigService.loadAndCache();
        } catch (DataAccessException exception) {
            // knowledge and indexing-worker hold read-only privileges on adi_sys_config (051)
            // and may start ahead of core on a fresh DB; concurrent core replicas can also
            // race on the initial insert. Reload cache and continue cleanly.
            log.info("Skipping default_locale persistence on read-only or contended startup; "
                    + "core owns adi_sys_config writes (reason: {})", exception.getMostSpecificCause().getMessage());
            sysConfigService.loadAndCache();
        }
    }

    public void checkAndInitFileOperator() {
        log.info("Initializing file operator...");
        LocalFileOperator.checkAndCreateDir(imagePath);
        LocalFileOperator.checkAndCreateDir(tmpImagePath);
        LocalFileOperator.checkAndCreateDir(thumbnailsPath);
        LocalFileOperator.checkAndCreateDir(filePath);
        LocalFileOperator.init(imagePath, tmpImagePath, filePath);
        AliyunOssFileOperator.init(aliyunOssFileHelper);
    }
}
