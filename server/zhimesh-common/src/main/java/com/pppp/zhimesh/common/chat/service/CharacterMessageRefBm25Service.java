package com.pppp.zhimesh.common.chat.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.pppp.zhimesh.common.chat.dto.KeywordHitDto;
import com.pppp.zhimesh.common.chat.dto.KeywordRefDto;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefBm25;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageRefBm25Mapper;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

@Slf4j
@Service
public class CharacterMessageRefBm25Service
        extends ServiceImpl<CharacterMessageRefBm25Mapper, CharacterMessageRefBm25> {

    public KeywordRefDto getByMsgUuid(String msgUuid) {
        List<CharacterMessageRefBm25> refs = getBaseMapper().listByMsgUuid(msgUuid);
        if (CollectionUtils.isEmpty(refs)) {
            return KeywordRefDto.builder().terms(Collections.emptyList()).hits(Collections.emptyList()).build();
        }
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        List<KeywordHitDto> hits = new ArrayList<>();
        for (CharacterMessageRefBm25 ref : refs) {
            if (ref == null) {
                continue;
            }
            if (StringUtils.isNotBlank(ref.getQueryTerms())) {
                try {
                    List<String> parsedTerms = JsonUtil.toList(ref.getQueryTerms(), String.class);
                    if (parsedTerms != null) {
                        parsedTerms.stream().filter(StringUtils::isNotBlank).forEach(terms::add);
                    }
                } catch (RuntimeException exception) {
                    log.warn("Unable to parse legacy BM25 query_terms payload, ignoring malformed JSON: {}",
                            exception.getMessage());
                }
            }
            hits.add(KeywordHitDto.builder()
                    .chunkUuid(ref.getChunkUuid())
                    .kbUuid(ref.getKbUuid())
                    .kbItemUuid(ref.getKbItemUuid())
                    .text(StringUtils.defaultString(ref.getContentSnapshot()))
                    .score(ref.getScore())
                    .rank(ref.getHitRank())
                    .build());
        }
        return KeywordRefDto.builder()
                .terms(new ArrayList<>(terms))
                .hits(hits)
                .build();
    }
}
