package com.pppp.zhimesh.common.chat.dto;

import lombok.Data;

@Data
public class CharacterPresetRelDto {
    private Long id;
    private String uuid;
    private Long userCharacterId;
    private Long presetCharacterId;
}
