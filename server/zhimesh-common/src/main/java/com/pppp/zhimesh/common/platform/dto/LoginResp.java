package com.pppp.zhimesh.common.platform.dto;

import lombok.Data;

@Data
public class LoginResp {

    private String token;
    private String name;
    private String email;
    private String activeTime;
    private String captchaId;
    private String uuid;
    private String avatar;
    private String locale;
}
