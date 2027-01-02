package com.pppp.zhimesh.chat.controller;

import com.pppp.zhimesh.common.platform.vo.SysConfigResp;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.util.LocalCache;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/sys/config")
@Validated
public class SysConfigController {

    @GetMapping(value = "/public/info")
    public SysConfigResp info() {
        SysConfigResp sysConfigResp = new SysConfigResp();
        sysConfigResp.setDefaultLocale(LocalCache.CONFIGS.getOrDefault(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE, "zh-CN"));
        sysConfigResp.setConversationEnabled(true);
        return sysConfigResp;
    }
}
