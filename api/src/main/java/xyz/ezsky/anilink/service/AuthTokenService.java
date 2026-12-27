package xyz.ezsky.anilink.service;

import cn.dev33.satoken.stp.SaTokenInfo;
import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import xyz.ezsky.anilink.model.entity.AuthRefreshToken;
import xyz.ezsky.anilink.model.entity.User;
import xyz.ezsky.anilink.repository.AuthRefreshTokenRepository;
import xyz.ezsky.anilink.repository.UserRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录令牌服务：短期 Access Token（Sa-Token）+ 长期 Refresh Token（数据库）。
 *
 * <p>Access Token 的 TTL 由每次登录/刷新时写入 Sa-Token 存储的绝对过期时间决定，
 * 配合 {@code PersistentSaTokenDao} 在容器重启后仍然有效；Refresh Token 只在签发时
 * 写入一次过期时间，后续每次刷新只换 Access Token，不会重置 Refresh Token 的有效期。</p>
 */
@Service
@Log4j2
public class AuthTokenService {

    private static final int REFRESH_TOKEN_BYTES = 48;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AuthRefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    private final long accessTokenTimeoutSeconds;
    private final long refreshTokenTimeoutSeconds;

    public AuthTokenService(
            AuthRefreshTokenRepository refreshTokenRepository,
            UserRepository userRepository,
            ObjectMapper objectMapper,
            @Value("${anilink.auth.access-token-timeout:7200}") long accessTokenTimeoutSeconds,
            @Value("${anilink.auth.refresh-token-timeout:2592000}") long refreshTokenTimeoutSeconds) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
        this.accessTokenTimeoutSeconds = accessTokenTimeoutSeconds > 0 ? accessTokenTimeoutSeconds : 7200L;
        this.refreshTokenTimeoutSeconds = refreshTokenTimeoutSeconds > 0 ? refreshTokenTimeoutSeconds : 2592000L;
    }

    /** 交互式登录成功后签发一对新令牌。 */
    public AuthTokens issueForLogin(Long userId) {
        StpUtil.login(userId, accessTokenTimeoutSeconds);
        SaTokenInfo tokenInfo = StpUtil.getTokenInfo();

        String refreshToken = generateRefreshToken();
        long now = System.currentTimeMillis();
        long refreshExpiresAt = now + refreshTokenTimeoutSeconds * 1000L;
        refreshTokenRepository.save(AuthRefreshToken.builder()
                .tokenHash(sha256(refreshToken))
                .userId(userId)
                .expiresAt(refreshExpiresAt)
                .createdAt(now)
                .build());

        long accessExpiresAt = now + Math.max(1L, tokenInfo.getTokenTimeout()) * 1000L;
        return new AuthTokens(tokenInfo, refreshToken, refreshExpiresAt, accessExpiresAt);
    }

    /**
     * 用 Refresh Token 换一个新的 Access Token。
     *
     * @throws InvalidRefreshTokenException Refresh Token 缺失、无效、已撤销或已过期
     */
    public AuthTokens refresh(String rawRefreshToken) {
        if (!StringUtils.hasText(rawRefreshToken)) {
            throw new InvalidRefreshTokenException("缺少 Refresh Token");
        }
        String presented = rawRefreshToken.trim();
        AuthRefreshToken record = refreshTokenRepository.findByTokenHash(sha256(presented))
                .orElseThrow(() -> new InvalidRefreshTokenException("Refresh Token 无效"));
        long now = System.currentTimeMillis();
        if (record.getRevokedAt() != null) {
            throw new InvalidRefreshTokenException("Refresh Token 已失效");
        }
        if (record.getExpiresAt() == null || record.getExpiresAt() <= now) {
            throw new InvalidRefreshTokenException("Refresh Token 已过期，请重新登录");
        }
        User user = userRepository.findById(record.getUserId())
                .orElseThrow(() -> new InvalidRefreshTokenException("账号不存在"));
        if (!Boolean.TRUE.equals(user.getIsActive())) {
            throw new InvalidRefreshTokenException("账号已被禁用");
        }

        record.setLastUsedAt(now);
        refreshTokenRepository.save(record);

        StpUtil.login(user.getId(), accessTokenTimeoutSeconds);
        SaTokenInfo tokenInfo = StpUtil.getTokenInfo();
        long accessExpiresAt = now + Math.max(1L, tokenInfo.getTokenTimeout()) * 1000L;
        // 不轮换、不延长 Refresh Token：它的过期时间仍然是签发时那个。
        return new AuthTokens(tokenInfo, presented, record.getExpiresAt(), accessExpiresAt);
    }

    /** 撤销单个 Refresh Token（退出登录时调用）。不存在或已撤销时静默返回。 */
    public void revoke(String rawRefreshToken) {
        if (!StringUtils.hasText(rawRefreshToken)) {
            return;
        }
        refreshTokenRepository.findByTokenHash(sha256(rawRefreshToken.trim())).ifPresent(record -> {
            if (record.getRevokedAt() == null) {
                record.setRevokedAt(System.currentTimeMillis());
                refreshTokenRepository.save(record);
            }
        });
    }

    /** 把令牌信息整理成登录/刷新接口的响应体（保留 SaTokenInfo 原有字段）。 */
    public Map<String, Object> toResponseData(AuthTokens tokens) {
        Map<String, Object> data = new LinkedHashMap<>(
                objectMapper.convertValue(tokens.tokenInfo(), new TypeReference<Map<String, Object>>() {
                }));
        data.put("refreshToken", tokens.refreshToken());
        data.put("refreshExpiresAt", tokens.refreshTokenExpiresAt());
        data.put("accessExpiresAt", tokens.accessTokenExpiresAt());
        return data;
    }

    @Transactional
    @Scheduled(fixedDelay = 60 * 60 * 1000L, initialDelay = 60 * 60 * 1000L)
    public void cleanupExpiredRefreshTokens() {
        try {
            long removed = refreshTokenRepository.deleteByExpiresAtBefore(System.currentTimeMillis());
            if (removed > 0) {
                log.debug("Cleaned {} expired refresh tokens", removed);
            }
        } catch (Exception e) {
            log.warn("Failed to clean expired refresh tokens", e);
        }
    }

    private static String generateRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** 一次签发的令牌集合（响应时再展开成 Map）。 */
    public record AuthTokens(SaTokenInfo tokenInfo, String refreshToken,
                             long refreshTokenExpiresAt, long accessTokenExpiresAt) {
    }

    public static class InvalidRefreshTokenException extends RuntimeException {
        public InvalidRefreshTokenException(String message) {
            super(message);
        }
    }
}
