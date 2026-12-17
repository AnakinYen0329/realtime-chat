package com.yensf.chat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Cross-instance fan-out: events are published to Redis Pub/Sub, every
 * instance forwards them to its own WebSocket subscribers. The originating
 * instance skips its own Redis echo (instanceId) and delivers directly, so
 * if Redis is down the single-instance case still works.
 */
@Service
public class BroadcastService {
    private static final Logger log = LoggerFactory.getLogger(BroadcastService.class);
    public static final String CHANNEL = "chat:events";
    public final String instanceId = UUID.randomUUID().toString();

    private final StringRedisTemplate redis;
    private final SimpMessagingTemplate messaging;
    private final ObjectMapper mapper;

    public BroadcastService(StringRedisTemplate redis, SimpMessagingTemplate messaging, ObjectMapper mapper) {
        this.redis = redis; this.messaging = messaging; this.mapper = mapper;
    }

    public record Envelope(String instanceId, String destination, String payloadJson) {}

    public void broadcast(String destination, Object payload) {
        messaging.convertAndSend(destination, payload);
        try {
            Envelope env = new Envelope(instanceId, destination, mapper.writeValueAsString(payload));
            redis.convertAndSend(CHANNEL, mapper.writeValueAsString(env));
        } catch (Exception e) {
            log.debug("Redis broadcast skipped ({}); local delivery already done", e.getMessage());
        }
    }

    /** Called by the Redis message listener on every instance. */
    public void onRedisMessage(String json) {
        try {
            Envelope env = mapper.readValue(json, Envelope.class);
            if (instanceId.equals(env.instanceId())) return; // already delivered locally
            messaging.convertAndSend(env.destination(), mapper.readTree(env.payloadJson()));
        } catch (Exception e) {
            log.warn("Failed to forward Redis event: {}", e.getMessage());
        }
    }
}
