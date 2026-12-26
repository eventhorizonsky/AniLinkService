package xyz.ezsky.anilink.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.ezsky.anilink.model.entity.AuthRefreshToken;

import java.util.Optional;

public interface AuthRefreshTokenRepository extends JpaRepository<AuthRefreshToken, Long> {

    Optional<AuthRefreshToken> findByTokenHash(String tokenHash);

    long deleteByExpiresAtBefore(long now);
}
