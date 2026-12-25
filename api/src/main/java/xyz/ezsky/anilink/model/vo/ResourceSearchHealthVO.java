package xyz.ezsky.anilink.model.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 资源搜索接口可用性快照。
 *
 * <p>自动补全的检索与候选刷新都依赖资源搜索节点，后台配置页和追番提示
 * 共用这份状态，避免出现“已开启自动补全但实际无法检索”的静默失败。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResourceSearchHealthVO {

    /** 是否已在站点配置中填写资源搜索节点地址 */
    private boolean configured;

    /** 最近一次探测是否成功 */
    private boolean available;

    /** 面向管理员的说明 */
    private String message;

    /** 最近一次探测耗时（毫秒） */
    private Long latencyMs;

    /** 最近一次探测时间 */
    private LocalDateTime checkedAt;

    /** 被探测的节点地址，用于配置变更后让缓存自动失效 */
    private String baseUrl;
}
