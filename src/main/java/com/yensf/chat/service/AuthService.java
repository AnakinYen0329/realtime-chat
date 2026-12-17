package com.yensf.chat.service;

import com.yensf.chat.domain.AppUser;
import com.yensf.chat.domain.RefreshToken;
import com.yensf.chat.repository.RefreshTokenRepository;
import com.yensf.chat.repository.UserRepository;
import com.yensf.chat.security.JwtService;
import com.yensf.chat.web.ApiException;
import com.yensf.chat.web.Dtos.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class AuthService {
    /** Body (Bearer token kept for API-client compatibility) + raw refresh token for the cookie. */
    public record AuthResult(AuthResponse body, String refreshToken) {}

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final PresenceService presence;
    private final RateLimiter rateLimiter;
    private final long refreshDays;
    private final SecureRandom random = new SecureRandom();
    private String dummyHash;

    public AuthService(UserRepository users, RefreshTokenRepository refreshTokens,
                       PasswordEncoder encoder, JwtService jwt,
                       PresenceService presence, RateLimiter rateLimiter,
                       @Value("${app.auth.refresh-days:14}") long refreshDays) {
        this.users = users; this.refreshTokens = refreshTokens;
        this.encoder = encoder; this.jwt = jwt;
        this.presence = presence; this.rateLimiter = rateLimiter;
        this.refreshDays = refreshDays;
    }

    @Transactional
    public AuthResult register(RegisterRequest req, String clientIp) {
        rateLimiter.checkAuth("register:" + clientIp);
        if (users.existsByUsernameIgnoreCase(req.username())) throw ApiException.conflict("帳號已被使用");
        if (users.existsByEmailIgnoreCase(req.email())) throw ApiException.conflict("Email 已被使用");
        String display = (req.displayName() == null || req.displayName().isBlank())
                ? req.username() : req.displayName().trim();
        AppUser u = users.save(new AppUser(req.username(), req.email(),
                encoder.encode(req.password()), display));
        return issue(u, UUID.randomUUID().toString(), false);
    }

    @Transactional
    public AuthResult login(LoginRequest req, String clientIp) {
        rateLimiter.checkAuth("login:" + clientIp + ":" + req.username().toLowerCase());
        AppUser u = users.findByUsernameIgnoreCase(req.username())
                .or(() -> users.findByEmailIgnoreCase(req.username()))
                .orElse(null);
        if (u == null) {
            // Compare against a dummy hash so unknown accounts take the same
            // time as wrong passwords (no account enumeration via timing).
            if (dummyHash == null) dummyHash = encoder.encode("dummy-password-for-timing");
            encoder.matches(req.password(), dummyHash);
            throw ApiException.unauthorized("帳號或密碼錯誤");
        }
        if (!encoder.matches(req.password(), u.getPasswordHash()))
            throw ApiException.unauthorized("帳號或密碼錯誤");
        return issue(u, UUID.randomUUID().toString(), true);
    }

    /**
     * Rotate: the presented refresh token is revoked and a new pair is issued
     * in the same family. Presenting an already-revoked token means it was
     * copied (reuse) — revoke the whole family so every session must re-login.
     */
    // noRollbackFor: reuse/expired paths revoke tokens then throw 401;
    // a rollback would undo the revocation.
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResult refresh(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) throw ApiException.unauthorized("請先登入");
        RefreshToken stored = refreshTokens.findByTokenHash(hash(rawToken))
                .orElseThrow(() -> ApiException.unauthorized("請先登入"));
        if (stored.isRevoked()) {
            refreshTokens.revokeFamily(stored.getFamilyId(), Instant.now());
            throw ApiException.unauthorized("登入已失效，請重新登入");
        }
        if (stored.isExpired()) {
            stored.revoke();
            throw ApiException.unauthorized("登入已過期，請重新登入");
        }
        stored.revoke();
        return issue(stored.getUser(), stored.getFamilyId(), true);
    }

    /** Revoke the presented refresh token (idempotent; unknown tokens are ignored). */
    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        refreshTokens.findByTokenHash(hash(rawToken)).ifPresent(RefreshToken::revoke);
    }

    private AuthResult issue(AppUser u, String familyId, boolean online) {
        refreshTokens.deleteExpiredForUser(u.getId(), Instant.now());
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        refreshTokens.save(new RefreshToken(u, hash(raw), familyId,
                Instant.now().plus(refreshDays, ChronoUnit.DAYS)));
        return new AuthResult(new AuthResponse(jwt.issue(u.getId(), u.getUsername()),
                UserDto.of(u, online && presence.isOnline(u.getId()))), raw);
    }

    static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional(readOnly = true)
    public AppUser requireUser(Long id) {
        return users.findById(id).orElseThrow(() -> ApiException.unauthorized("請先登入"));
    }
}
