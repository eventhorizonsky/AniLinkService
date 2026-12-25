package xyz.ezsky.anilink.model.vo;

import lombok.Builder;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
public class BatchActionResultVO {
    private int affected;
    @Builder.Default
    private List<Long> skippedIds = new ArrayList<>();
    @Builder.Default
    private List<String> errors = new ArrayList<>();
}
