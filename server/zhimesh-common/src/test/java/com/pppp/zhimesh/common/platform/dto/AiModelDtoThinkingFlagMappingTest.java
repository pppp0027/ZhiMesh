package com.pppp.zhimesh.common.platform.dto;

import com.pppp.zhimesh.common.platform.entity.AiModel;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 管理端模型编辑链对「默认关思考」字段的透传锁：AdminModelController → AiModelService
 * 的 addOne/edit 不逐字段搬运，而是 Spring BeanUtils.copyProperties 按属性名匹配复制
 * （search/listEnable 的 DTO 回程同理）。本测试锁死 isDefaultCloseThinking 在 DTO↔实体
 * 双向的属性名契约——任一侧改名/拼错都会让开关在管理端静默丢失，此处即红。
 * <p>
 * Passthrough lock for the "default close thinking" flag on the admin model
 * edit chain: AdminModelController → AiModelService addOne/edit does not move
 * fields one by one but copies via Spring BeanUtils.copyProperties by matching
 * property name (and search/listEnable map entities back to DTOs the same
 * way). This test pins the isDefaultCloseThinking property-name contract in
 * both directions — a rename or typo on either side would silently drop the
 * switch in the admin chain and turn this test red.
 */
class AiModelDtoThinkingFlagMappingTest {

    @Test
    void defaultCloseThinkingFlowsFromDtoToEntityAndBack() {
        // 写链（addOne/edit）：DTO → 实体，true/false/null（部分更新）原样透传
        // Write chain (addOne/edit): DTO → entity carries true/false/null
        // (partial update) as-is
        assertCopy(true, true);
        assertCopy(false, false);

        AiModelDto nullDto = new AiModelDto();
        nullDto.setIsDefaultCloseThinking(null);
        AiModel nullEntity = new AiModel();
        BeanUtils.copyProperties(nullDto, nullEntity);
        assertThat(nullEntity.getIsDefaultCloseThinking()).isNull();

        // 读链（search/listEnable）：实体 → DTO，管理端表单能拿到当前值
        // Read chain (search/listEnable): entity → DTO exposes the current
        // value to the admin form
        AiModel entity = new AiModel();
        entity.setIsDefaultCloseThinking(true);
        AiModelDto dto = new AiModelDto();
        BeanUtils.copyProperties(entity, dto);
        assertThat(dto.getIsDefaultCloseThinking()).isTrue();
    }

    /** 双向断言辅助 / Bidirectional copy assertion helper. */
    private static void assertCopy(Boolean value, Boolean expected) {
        AiModelDto dto = new AiModelDto();
        dto.setIsDefaultCloseThinking(value);
        AiModel entity = new AiModel();
        BeanUtils.copyProperties(dto, entity);
        assertThat(entity.getIsDefaultCloseThinking()).isEqualTo(expected);
    }
}
