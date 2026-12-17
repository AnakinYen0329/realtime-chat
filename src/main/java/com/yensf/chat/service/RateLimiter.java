package com.yensf.chat.service;

import com.yensf.chat.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window limiter shared across instances via Redis (sorted set +
 * Lua, atomic check-and-add). If Redis is unreachable it degrades to the
 * per-instance in-memory window so chat/auth keep working.
 */
@Component
public class RateLimiter {
    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>("""
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', tonumber(ARGV[1]) - tonumber(ARGV[2]))
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[3]) then return 0 end
            redis.call('ZADD', KEYS[1], ARGV[1], ARGV[4])
            redis.call('PEXPIRE', KEYS[1], ARGV[2])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final int authPerMinute;
    private final int messagePerMinute;

    @Autowired
    public RateLimiter(StringRedisTemplate redis,
                       @Value("${app.rate-limit.auth-per-minute:10}") int authPerMinute,
                       @Value("${app.rate-limit.message-per-minute:60}") int messagePerMinute) {
        this.redis = redis;
        this.authPerMinute = authPerMinute;
        this.messagePerMinute = messagePerMinute;
    }

    public RateLimiter(int authPerMinute, int messagePerMinute) {
        this(null, authPerMinute, messagePerMinute);
    }

    public void checkAuth(String key) { check("auth:" + key, authPerMinute); }
    public void checkMessage(Long userId) { check("msg:" + userId, messagePerMinute); }

    /** Returns false instead of throwing (typing indicators are dropped silently). */
    public boolean allow(String key, int perMinute) {
        if (redis != null) {
            try {
                Long ok = redis.execute(SCRIPT, List.of("ratelimit:" + key),
                        String.valueOf(System.currentTimeMillis()), "60000",
                        String.valueOf(perMinute), UUID.randomUUID().toString());
                if (ok != null) return ok == 1L;
            } catch (Exception e) {
                log.warn("Redis rate limit unavailable, degrading to memory: {}", e.getMessage());
            }
        }
        return allowInMemory(key, perMinute);
    }

    private boolean allowInMemory(String key, int perMinute) {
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
