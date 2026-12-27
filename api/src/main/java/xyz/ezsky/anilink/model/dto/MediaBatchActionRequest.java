package xyz.ezsky.anilink.model.dto;

import lombok.Data;

import java.util.List;

@Data
public class MediaBatchActionRequest {
    private List<Long> ids;
}
