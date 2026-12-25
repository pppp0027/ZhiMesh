package com.pppp.zhimesh.common.platform.languagemodel.data;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractImageModelService;
import lombok.Data;
import lombok.EqualsAndHashCode;

@EqualsAndHashCode(callSuper = true)
@Data
public class ImageModelInfo extends ModelInfo {

    @JsonIgnore
    private AbstractImageModelService modelService;
}
