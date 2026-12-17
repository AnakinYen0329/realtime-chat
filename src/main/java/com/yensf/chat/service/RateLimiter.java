package com.yensf.chat.service;

import com.yensf.chat.web.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small in-memory sliding-window limiter (per instance). Enough to stop
 * credential stuffing / message flooding on a single-instance deployment;
 * a multi-instance deployment should move this to Redis.
 */
@Component
public class RateLimiter {
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final int authPerMinute;
    private final int messagePerMinute;

    public RateLimiter(@Value("${app.rate-limit.auth-per-minute:10}") int authPerMinute,
                       @Value("${app.rate-limit.message-per-minute:60}") int messagePerMinute) {
        this.authPerMinute = authPerMinute;
        this.messagePerMinute = messagePerMinute;
    }

    public void checkAuth(String key) { check("auth:" + key, authPerMinute); }
    public void checkMessage(Long userId) { check("msg:" + userId, messagePerMinute); }

    /** Returns false instead of throwing (typing indicators are dropped silently). */
    public boolean allow(String key, int perMinute) {
        long now = System.currentTimeMillis();
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() >= 60_000) q.pollFirst();
            if (q.size() >= perMinute) return false;
            q.addLast(now);
            return true;
        }
    }

    private void check(String key, int perMinute) {
        if (!allow(key, perMinute)) throw ApiException.tooMany("操作太頻繁，請稍後再試");
    }
}
