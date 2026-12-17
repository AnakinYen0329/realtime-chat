package com.yensf.chat.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** httpOnly auth cookies: access (short-lived JWT) + refresh (rotating, path-scoped). */
@Component
public class AuthCookies {
    public static final String ACCESS = "access_token";
    public static final String REFRESH = "refresh_token";

    private final boolean secure;
    private final long accessMinutes;
    private final long refreshDays;

    public AuthCookies(@Value("${app.auth.cookie-secure:false}") boolean secure,
                       @Value("${app.jwt.expiration-minutes:15}") long accessMinutes,
                       @Value("${app.auth.refresh-days:14}") long refreshDays) {
        this.secure = secure; this.accessMinutes = accessMinutes; this.refreshDays = refreshDays;
    }

    public ResponseCookie access(String jwt) {
        return base(ACCESS, jwt, "/").maxAge(Duration.ofMinutes(accessMinutes)).build();
    }
    public ResponseCookie refresh(String raw) {
        return base(REFRESH, raw, "/api/auth").maxAge(Duration.ofDays(refreshDays)).build();
    }
    public ResponseCookie clearAccess() { return base(ACCESS, "", "/").maxAge(Duration.ZERO).build(); }
    public ResponseCookie clearRefresh() { return base(REFRESH, "", "/api/auth").maxAge(Duration.ZERO).build(); }

    private ResponseCookie.ResponseCookieBuilder base(String name, String value, String path) {
        // SameSite=Lax keeps cross-site POSTs from carrying the cookie (CSRF),
        // while same-site navigation/fetch and the WebSocket upgrade still do.
        return ResponseCookie.from(name, value).httpOnly(true).secure(secure)
                .sameSite("Lax").path(path);
    }

    public static String read(HttpServletRequest req, String name) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) if (name.equals(c.getName())) return c.getValue();
        return null;
    }
}
