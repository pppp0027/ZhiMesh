package com.pppp.zhimesh.platform.service;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.SysConfig;
import com.pppp.zhimesh.platform.file.AliyunOssFileHelper;
import com.pppp.zhimesh.platform.util.LocalCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies {@link Initializer} survives read-only {@code adi_sys_config} roles
 * (051 knowledge/worker processes booting ahead of core on a fresh DB).
 */
class InitializerTest {

    @TempDir
    Path tempDir;

    private String previousLocale;

    @BeforeEach
    void captureCache() {
        previousLocale = LocalCache.CONFIGS.remove(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE);
    }

    @AfterEach
    void restoreCache() {
        if (previousLocale != null) {
            LocalCache.CONFIGS.put(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE, previousLocale);
        } else {
            LocalCache.CONFIGS.remove(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE);
        }
    }

    @Test
    void readOnlySysConfigRoleDoesNotCrashStartupWhenDefaultLocaleIsMissing() {
        Initializer initializer = new Initializer();
        SysConfigService sysConfigService = mock(SysConfigService.class);
        AiModelService aiModelService = mock(AiModelService.class);
        AliyunOssFileHelper ossHelper = mock(AliyunOssFileHelper.class);
        ZhiMeshProperties props = new ZhiMeshProperties();
        ZhiMeshProperties.Encrypt encrypt = new ZhiMeshProperties.Encrypt();
        encrypt.setAesKey("0123456789abcdef");
        props.setEncrypt(encrypt);

        when(sysConfigService.save(any(SysConfig.class)))
                .thenThrow(new PermissionDeniedDataAccessException("permission denied for table adi_sys_config", null));

        ReflectionTestUtils.setField(initializer, "sysConfigService", sysConfigService);
        ReflectionTestUtils.setField(initializer, "aiModelService", aiModelService);
        ReflectionTestUtils.setField(initializer, "aliyunOssFileHelper", ossHelper);
        ReflectionTestUtils.setField(initializer, "adiProperties", props);
        ReflectionTestUtils.setField(initializer, "imagePath", tempDir.resolve("images").toString());
        ReflectionTestUtils.setField(initializer, "tmpImagePath", tempDir.resolve("tmp").toString());
        ReflectionTestUtils.setField(initializer, "thumbnailsPath", tempDir.resolve("thumbs").toString());
        ReflectionTestUtils.setField(initializer, "filePath", tempDir.resolve("files").toString());

        assertDoesNotThrow(initializer::init);

        verify(sysConfigService, times(1)).save(any(SysConfig.class));
        verify(sysConfigService, times(2)).loadAndCache();
        verify(aiModelService).init();
    }
}
