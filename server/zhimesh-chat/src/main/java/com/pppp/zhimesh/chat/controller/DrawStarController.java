package com.pppp.zhimesh.chat.controller;

import com.pppp.zhimesh.common.chat.dto.DrawDto;
import com.pppp.zhimesh.common.chat.dto.DrawListResp;
import com.pppp.zhimesh.common.chat.service.DrawService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.annotation.Resource;
import jakarta.validation.constraints.NotBlank;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/draw/star")
@Validated
public class DrawStarController {

    @Resource
    private DrawService drawService;

    @GetMapping("/mine")
    public DrawListResp myStars(@RequestParam Long maxId, @RequestParam int pageSize) {
        return drawService.listStarred(maxId, pageSize);
    }

    @Operation(summary = "将绘图任务设置为公开或私有 | Toggle Draw Star")
    @PostMapping("/toggle/{uuid}")
    public DrawDto star(@PathVariable @NotBlank String uuid) {
        return drawService.toggleStar(uuid);
    }
}
