package xyz.ezsky.anilink.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 追番记录VO
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AnimeFollowVO {
    
    private Long id;
    
    private Long userId;
    
    private Long animeId;

    /**
     * Bangumi subject ID（从 Bangumi 拉取或绑定后回写）；
     * animeId 为空时前端据此进入 bgmMode 详情 /anime/bgm/{bangumiSubjectId}
     */
    private Long bangumiSubjectId;

    private String animeTitle;
    
    private String imageUrl;
    
    /**
     * 追番状态：wish(想看)/watched(看过)/watching(在看)/on_hold(搁置)/dropped(抛弃)
     */
    private String status;
    
    /**
     * 用户的标签，用于分类管理
     */
    private String tags;

    /**
     * 未读剧集数（关联 messages 表 episode_update 未读消息，按 episodeId 去重统计）
     */
    private Integer unreadEpisodeCount;

    /**
     * 本次追番是否已触发后台自动补全（仅追番/更新状态响应中返回）。
     */
    private Boolean autoFillTriggered;

    /**
     * 自动补全触发后的提示文案（仅 autoFillTriggered=true 时返回）。
     */
    private String autoFillMessage;

    private LocalDateTime followAt;
    
    private LocalDateTime updatedAt;
}
