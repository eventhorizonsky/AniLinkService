package xyz.ezsky.anilink.model.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户实体类
 */
@Entity
@Table(name = "users")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class User {
    
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    
    @Column(unique = true, nullable = false, length = 50)
    private String username;
    
    @Column(nullable = false)
    private String passwordHash;
    
    @Column(unique = true, length = 100)
    private String email;

    @Column(name = "remote_access_token", unique = true, length = 128)
    private String remoteAccessToken;

    @Column(name = "mcp_api_key", unique = true, length = 128)
    private String mcpApiKey;

    @Column(name = "bangumi_access_token", length = 255)
    private String bangumiAccessToken;

    @Column(name = "bangumi_username", length = 100)
    private String bangumiUsername;

    @Column(name = "bangumi_nickname", length = 100)
    private String bangumiNickname;

    @Column(name = "bangumi_user_id")
    private Long bangumiUserId;

    /** Bangumi /v0/me 返回的用户资料 JSON（头像、主页地址等），绑定或验证成功时持久化。 */
    @Column(name = "bangumi_profile_json", columnDefinition = "TEXT")
    private String bangumiProfileJson;

    /** 最近一次验证结果：true 有效 / false 过期或无效 / null 尚未验证。 */
    @Column(name = "bangumi_token_valid")
    private Boolean bangumiTokenValid;

    /** 最近一次验证时间。 */
    @Column(name = "bangumi_token_checked_at")
    private LocalDateTime bangumiTokenCheckedAt;

    /**
     * 当前头像地址：外部 URL（Bangumi/QQ）或本站上传头像端点。
     */
    @Column(name = "avatar_url", length = 1024)
    private String avatarUrl;

    /**
     * 头像来源：bangumi / qq / upload；为空表示使用用户名首字母。
     */
    @Column(name = "avatar_source", length = 20)
    private String avatarSource;

    /**
     * 用户配置的 QQ 号，用于生成 QQ 头像直链。
     */
    @Column(name = "qq_number", length = 20)
    private String qqNumber;
    
    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;
    
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
    
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
    
    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }
    
    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
