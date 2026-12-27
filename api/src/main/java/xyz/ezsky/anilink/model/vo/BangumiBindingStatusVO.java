package xyz.ezsky.anilink.model.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class BangumiBindingStatusVO {
    private Boolean bound;
    /** 最近一次验证结果：true 有效；false 未验证/无效，需结合 tokenExpired 判断 */
    private Boolean tokenValid;
    private Boolean tokenExpired;
    private Long bangumiUserId;
    private String bangumiUsername;
    private String bangumiNickname;
    private Object profile;
    private String statusMessage;
    /** 最近一次验证时间（epoch 毫秒）；null 表示尚未验证 */
    private Long tokenCheckedAt;
}
