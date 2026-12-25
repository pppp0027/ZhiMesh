package com.pppp.zhimesh.common.chat.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.chat.dto.PromptsSaveReq;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.chat.dto.PromptDto;
import com.pppp.zhimesh.common.chat.dto.PromptListResp;
import com.pppp.zhimesh.common.chat.entity.Prompt;
import com.pppp.zhimesh.common.chat.mapper.PromptMapper;
import com.pppp.zhimesh.kernel.util.LocalDateTimeUtil;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class PromptService extends ServiceImpl<PromptMapper, Prompt> {

    public List<PromptDto> getAll(long userId) {
        List<Prompt> prompts = this.lambdaQuery().eq(Prompt::getUserId, userId).list();
        return MPPageUtil.convertToList(prompts, PromptDto.class);
    }

    public Page<PromptDto> search(String keyword, int currentPage, int pageSize) {
        Page<Prompt> promptPage;
        if (StringUtils.isNotBlank(keyword)) {
            promptPage = this.lambdaQuery()
                    .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                    
                    .like(Prompt::getAct, keyword)
                    .page(new Page<>(currentPage, pageSize));
        } else {
            promptPage = this.lambdaQuery()
                    .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                    
                    .page(new Page<>(currentPage, pageSize));
        }
        return MPPageUtil.convertToPage(promptPage, new Page<>(), PromptDto.class);
    }

    public List<PromptDto> autocomplete(String keyword) {
        List<Prompt> promptPage;
        if (StringUtils.isNotBlank(keyword)) {
            promptPage = this.lambdaQuery()
                    .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                    
                    .like(Prompt::getAct, keyword)
                    .last("limit 10")
                    .list();
        } else {
            promptPage = this.lambdaQuery()
                    .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                    
                    .last("limit 10")
                    .list();
        }
        return MPPageUtil.convertToList(promptPage, PromptDto.class);
    }

    public PromptListResp listByMinUpdateTime(LocalDateTime minUpdateTime) {
        LocalDateTime tmpUpdatTime = minUpdateTime;
        if (null == tmpUpdatTime) {
            tmpUpdatTime = LocalDateTime.of(2023, 1, 1, 1, 1);
        }
        PromptListResp resp = new PromptListResp();
        List<Prompt> list = this.lambdaQuery()
                .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                .gt(Prompt::getUpdateTime, tmpUpdatTime)
                .orderByAsc(Prompt::getUpdateTime, Prompt::getId)
                .last("limit 100")
                .list();
        if (list.isEmpty()) {
            resp.setMaxUpdateTime(LocalDateTimeUtil.format(LocalDateTime.now()));
            resp.setPrompts(new ArrayList<>());
            return resp;
        }
        LocalDateTime maxUpdateTime = list.stream().reduce((a, b) -> {
            if (a.getUpdateTime().isAfter(b.getUpdateTime())) {
                return a;
            }
            return b;
        }).get().getUpdateTime();
        List<PromptDto> promptDtos = MPPageUtil.convertToList(list, PromptDto.class);
        resp.setMaxUpdateTime(LocalDateTimeUtil.format(maxUpdateTime));
        resp.setPrompts(promptDtos);
        return resp;
    }

    public Map<String, Long> savePrompts(PromptsSaveReq savePromptsReq) {
        Map<String, Long> titleToId = new HashMap<>();

        Long userId = ThreadContext.getCurrentUserId();
        for (PromptDto promptDto : savePromptsReq.getPrompts()) {

            String title = promptDto.getAct();
            Prompt prompt = new Prompt();

            Prompt existOne = this.lambdaQuery()
                    .eq(Prompt::getUserId, userId)
                    .eq(Prompt::getAct, title)
                    
                    .one();
            if (null != existOne) {
                //modify
                prompt.setId(existOne.getId());
                prompt.setUserId(userId);
                prompt.setAct(title);
                prompt.setPrompt(promptDto.getPrompt());
                this.updateById(prompt);
                titleToId.put(title, existOne.getId());
            } else {
                //create
                prompt.setUserId(userId);
                prompt.setAct(title);
                prompt.setPrompt(promptDto.getPrompt());
                this.save(prompt);

                Prompt addedOne = this.lambdaQuery()
                        .eq(Prompt::getUserId, userId)
                        .eq(Prompt::getAct, title)
                        .one();
                titleToId.put(title, addedOne.getId());
            }
        }
        return titleToId;
    }

    public boolean softDelete(Long id) {
        Prompt prompt = this.lambdaQuery()
                .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                .eq(Prompt::getId, id)
                
                .one();
        if (null == prompt) {
            return false;
        }
        return this.removeById(id);
    }

    public boolean edit(Long id, String title, String remark) {
        Prompt prompt = this.lambdaQuery()
                .eq(Prompt::getId, id)
                .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                
                .one();
        if (null == prompt) {
            return false;
        }
        Prompt updateOne = new Prompt();
        updateOne.setId(id);
        updateOne.setAct(title);
        updateOne.setPrompt(remark);
        return this.updateById(updateOne);
    }

    public List<PromptDto> search(String keyword) {
        List<Prompt> prompts = this.lambdaQuery()
                .eq(Prompt::getUserId, ThreadContext.getCurrentUserId())
                .like(Prompt::getAct, keyword)
                .last("limit 10")
                .list();
        return MPPageUtil.convertToList(prompts, PromptDto.class);
    }
}
