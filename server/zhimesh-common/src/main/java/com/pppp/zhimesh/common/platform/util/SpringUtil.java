package com.pppp.zhimesh.common.platform.util;

import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.service.SysConfigService;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.MessageSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Slf4j
@Component
public class SpringUtil implements ApplicationContextAware {

    private static ApplicationContext applicationContext;

    static {
        BaseException.setMessageResolver(SpringUtil::getMessage);
    }

    @Override
    public void setApplicationContext(@NotNull ApplicationContext applicationContext) throws BeansException {
        SpringUtil.applicationContext = applicationContext;
        BaseException.setMessageResolver(SpringUtil::getMessage);
    }

    public static <T> T getBean(String name, Class<T> clazz) {
        return applicationContext.getBean(name, clazz);
    }

    public static <T> T getBean(Class<T> clazz) {
        return applicationContext.getBean(clazz);
    }

    public static String getProperty(String key) {
        return applicationContext.getEnvironment().getProperty(key);
    }

    public static String getMessage(String key) {
        MessageSource messageSource = applicationContext.getBean(MessageSource.class);
        Locale locale = getCurrentUserLocale();
        return messageSource.getMessage(key, null, locale);
    }

    public static String getMessage(String key, String... args) {
        MessageSource messageSource = applicationContext.getBean(MessageSource.class);
        Locale locale = getCurrentUserLocale();
        return messageSource.getMessage(key, args, locale);
    }

    public static String getMessage(String key, Locale locale, String... args) {
        MessageSource messageSource = applicationContext.getBean(MessageSource.class);
        return messageSource.getMessage(key, args, locale);
    }

    private static Locale getCurrentUserLocale() {
        try {
            User user = ThreadContext.getCurrentUser();
            if (user != null && StringUtils.isNotBlank(user.getLocale())) {
                return Locale.forLanguageTag(user.getLocale());
            }
        } catch (Exception e) {
            log.warn("Failed to get current user locale, falling back to system config", e);
        }
        String sysLocale = SysConfigService.getByKey(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE);
        if (StringUtils.isNotBlank(sysLocale)) {
            return Locale.forLanguageTag(sysLocale);
        }
        return Locale.getDefault();
    }
}
