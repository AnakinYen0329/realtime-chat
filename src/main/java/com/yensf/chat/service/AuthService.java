package com.yensf.chat.service;

import com.yensf.chat.domain.AppUser;
import com.yensf.chat.repository.UserRepository;
import com.yensf.chat.security.JwtService;
import com.yensf.chat.web.ApiException;
import com.yensf.chat.web.Dtos.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final PresenceService presence;
    private final RateLimiter rateLimiter;
    private String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder encoder, JwtService jwt,
                       PresenceService presence, RateLimiter rateLimiter) {
        this.users = users; this.encoder = encoder; this.jwt = jwt;
        this.presence = presence; this.rateLimiter = rateLimiter;
    }

    @Transactional
    public AuthResponse register(RegisterRequest req, String clientIp) {
        rateLimiter.checkAuth("register:" + clientIp);
        if (users.existsByUsernameIgnoreCase(req.username())) throw ApiException.conflict("帳號已被使用");
        if (users.existsByEmailIgnoreCase(req.email())) throw ApiException.conflict("Email 已被使用");
        String display = (req.displayName() == null || req.displayName().isBlank())
                ? req.username() : req.displayName().trim();
        AppUser u = users.save(new AppUser(req.username(), req.email(),
                encoder.encode(req.password()), display));
        return new AuthResponse(jwt.issue(u.getId(), u.getUsername()), UserDto.of(u, false));
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest req, String clientIp) {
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
        return new AuthResponse(jwt.issue(u.getId(), u.getUsername()),
                UserDto.of(u, presence.isOnline(u.getId())));
    }

    @Transactional(readOnly = true)
    public AppUser requireUser(Long id) {
        return users.findById(id).orElseThrow(() -> ApiException.unauthorized("請先登入"));
    }
}
