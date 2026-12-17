package com.yensf.chat.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Online presence backed by Redis (key presence:{userId}, TTL) so multiple
 * backend instances share one view; sessions are counted per user so closing
 * one tab does not mark the user offline while another tab is still open.
 * A scheduled refresh keeps the TTL alive for long-lived connections.
 * If Redis is unavailable it degrades to in-memory state for this instance.
 */
@Service
public class PresenceService {
    private static final Logger log = LoggerFactory.getLogger(PresenceService.class);
    private static final Duration TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redis;
    private final Map<Long, Set<String>> sessions = new ConcurrentHashMap<>();
    private volatile boolean redisDown = false;

    public PresenceService(StringRedisTemplate redis) { this.redis = redis; }

    /** Returns true if this was the user's first session (went online). */
    public boolean markOnline(Long userId, String sessionId) {
        Set<String> set = sessions.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet());
        boolean first = set.isEmpty();
        set.add(sessionId == null ? "default" : sessionId);
        touch(userId);
        return first;
    }

    /** Returns true if that was the user's last session (went offline). */
    public boolean markOffline(Long userId, String sessionId) {
        Set<String> set = sessions.get(userId);
        if (set != null) {
            set.remove(sessionId == null ? "default" : sessionId);
            if (!set.isEmpty()) return false;
            sessions.remove(userId);
        }
        try { redis.delete(key(userId)); } catch (Exception e) { noteDown(e); }
        return true;
    }

    public boolean isOnline(Long userId) {
        Set<String> set = sessions.get(userId);
        if (set != null && !set.isEmpty()) return true;
        try {
            return Boolean.TRUE.equals(redis.hasKey(key(userId)));
        } catch (Exception e) {
            noteDown(e);
            return false;
        }
    }

    /** Keep presence TTL alive while connections stay open (heartbeat). */
    @Scheduled(fixedDelay = 60_000)
    public void refreshPresence() {
        for (Long userId : sessions.keySet()) touch(userId);
    }

    private void touch(Long userId) {
        try {
            redis.opsForValue().set(key(userId), "1", TTL);
            redisDown = false;
        } catch (Exception e) { noteDown(e); }
    }

    private String key(Long userId) { return "presence:" + userId; }
    private void noteDown(Exception e) {
        if (!redisDown) { redisDown = true; log.warn("Redis presence unavailable, using in-memory fallback: {}", e.getMessage()); }
    }
}
