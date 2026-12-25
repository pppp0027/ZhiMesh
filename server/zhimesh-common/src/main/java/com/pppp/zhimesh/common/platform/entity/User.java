package com.pppp.zhimesh.common.platform.entity;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.kernel.base.BaseEntity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.pppp.zhimesh.kernel.enums.UserStatusEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

@EqualsAndHashCode(callSuper = true)
@Data
@TableName("adi_user")
@Schema(title = "User对象")
public class User extends BaseEntity implements KnowledgePrincipal.UserIdentity {

    @Schema(name = "用户名称 | Username")
    @TableField("name")
    private String name;

    @TableField("email")
    private String email;

    @TableField("password")
    private String password;

    @TableField("uuid")
    private String uuid;

    @Schema(name = "Public path of the user's avatar")
    @TableField("avatar")
    private String avatar;

    @Schema(name = "token quota in one day")
    @TableField("quota_by_token_daily")
    private Integer quotaByTokenDaily;

    @Schema(name = "token quota in one month")
    @TableField("quota_by_token_monthly")
    private Integer quotaByTokenMonthly;

    @Schema(name = "request quota in one day")
    @TableField("quota_by_request_daily")
    private Integer quotaByRequestDaily;

    @Schema(name = "request quota in one month")
    @TableField("quota_by_request_monthly")
    private Integer quotaByRequestMonthly;

    @TableField("quota_by_image_daily")
    private Integer quotaByImageDaily;

    @TableField("quota_by_image_monthly")
    private Integer quotaByImageMonthly;

    @TableField("user_status")
    private UserStatusEnum userStatus;

    @TableField("active_time")
    private LocalDateTime activeTime;

    @Schema(title = "是否管理员（0：否，1：是） | Is Admin (0: No, 1: Yes)")
    @TableField(value = "is_admin")
    private Boolean isAdmin;

    @Schema(name = "User locale preference, empty string means follow global setting")
    @TableField(value = "locale")
    private String locale = "";
}
