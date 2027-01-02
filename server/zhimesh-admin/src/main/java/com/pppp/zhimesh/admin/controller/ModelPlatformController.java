package com.pppp.zhimesh.admin.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.platform.dto.GatewayConnectionTestResp;
import com.pppp.zhimesh.platform.dto.GatewayModelSyncReq;
import com.pppp.zhimesh.platform.dto.GatewayModelSyncResp;
import com.pppp.zhimesh.platform.dto.ModelPlatformDto;
import com.pppp.zhimesh.platform.dto.ModelPlatformSearchReq;
import com.pppp.zhimesh.platform.service.GatewayCatalogSyncService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "模型网关通道管理 | Model Gateway Channel Management", description = "模型网关通道管理 | Model Gateway Channel Management")
@RestController
@RequestMapping("/admin/model-platform")
@Validated
public class ModelPlatformController {

    @Resource
    private ModelPlatformService modelPlatformService;

    @Resource
    private GatewayCatalogSyncService gatewayCatalogSyncService;

    @Operation(summary = "搜索模型网关通道 | Search Model Gateway Channels")
    @PostMapping("/search")
    public Page<ModelPlatformDto> page(@RequestBody ModelPlatformSearchReq searchReq,
                                       @NotNull @Min(1) Integer currentPage,
                                       @NotNull @Min(10) Integer pageSize) {
        return modelPlatformService.search(searchReq, currentPage, pageSize);
    }

    @Operation(summary = "添加模型网关通道 | Add Model Gateway Channel")
    @PostMapping("/add")
    public ModelPlatformDto addOne(@RequestBody ModelPlatformDto dto) {
        return modelPlatformService.addOne(dto);
    }

    @Operation(summary = "编辑模型网关通道 | Edit Model Gateway Channel")
    @PostMapping("/edit")
    public ModelPlatformDto edit(@RequestBody ModelPlatformDto dto) {
        return modelPlatformService.edit(dto);
    }

    @Operation(summary = "删除模型网关通道 | Delete Model Gateway Channel")
    @PostMapping("/del/{id}")
    public void delete(@PathVariable Long id) {
        modelPlatformService.softDelete(id);
    }

    @Operation(summary = "测试网关连通性 | Test Gateway Connection")
    @PostMapping("/{id}/test")
    public GatewayConnectionTestResp testConnection(@PathVariable Long id) {
        return gatewayCatalogSyncService.testConnection(id);
    }

    @Operation(summary = "从网关同步模型目录 | Sync Models From Gateway /v1/models")
    @PostMapping("/{id}/sync-models")
    public GatewayModelSyncResp syncModels(@PathVariable Long id,
                                           @RequestParam(required = false) Boolean dryRun,
                                           @RequestBody(required = false) GatewayModelSyncReq req) {
        boolean effectiveDryRun = dryRun != null
                ? dryRun
                : (req == null || req.getDryRun() == null || req.getDryRun());
        return gatewayCatalogSyncService.syncModels(id, effectiveDryRun);
    }

    @Operation(summary = "加密存量明文网关密钥（幂等） | Encrypt Legacy Plaintext Gateway API Keys")
    @PostMapping("/encrypt-legacy-keys")
    public Map<String, Integer> encryptLegacyKeys() {
        return Map.of("encryptedCount", modelPlatformService.encryptUnencryptedApiKeys());
    }
}
