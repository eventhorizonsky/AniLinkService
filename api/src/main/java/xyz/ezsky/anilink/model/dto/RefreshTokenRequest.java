package xyz.ezsky.anilink.model.dto;

import lombok.Data;

/**
 * 刷新访问令牌 / 退出登录请求。
 */
@Data
public class RefreshTokenRequest {
    private String refreshToken;
}
