package com.yensf.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yensf.chat.security.JwtService;
import com.yensf.chat.service.BroadcastService;
import com.yensf.chat.service.PresenceService;
import com.yensf.chat.service.RateLimiter;
import com.yensf.chat.service.ChatService;
import com.yensf.chat.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServiceUnitTest {

    @Test
    void jwtRoundTripAndTamperRejected() {
        JwtService jwt = new JwtService("test-secret-test-secret-test-secret-32bytes", 60);
        String token = jwt.issue(42L, "alice");
        assertThat(jwt.parseUserId(token)).isEqualTo(42L);
        assertThat(jwt.parseUserId(token + "x")).isNull();
        assertThat(jwt.parseUserId("not-a-token")).isNull();
    }

    @Test
    void jwtShortSecretFailsFast() {
        assertThatThrownBy(() -> new JwtService("short", 60))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void presenceFallsBackToMemoryWhenRedisDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        doThrow(new RuntimeException("connection refused")).when(ops).set(anyString(), anyString(), any());
        when(redis.hasKey(anyString())).thenThrow(new RuntimeException("connection refused"));
        when(redis.delete(anyString())).thenThrow(new RuntimeException("connection refused"));

        PresenceService presence = new PresenceService(redis);
        assertThat(presence.markOnline(7L, "s1")).isTrue();
        assertThat(presence.markOnline(7L, "s2")).isFalse(); // second tab
        assertThat(presence.isOnline(7L)).isTrue();   // in-memory fallback
        assertThat(presence.isOnline(8L)).isFalse();
        assertThat(presence.markOffline(7L, "s1")).isFalse(); // one tab still open
        assertThat(presence.isOnline(7L)).isTrue();
        assertThat(presence.markOffline(7L, "s2")).isTrue();
        assertThat(presence.isOnline(7L)).isFalse();
    }

    @Test
    void broadcastDeliversLocallyEvenWhenRedisDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.convertAndSend(anyString(), anyString()))
                .thenThrow(new RuntimeException("connection refused"));
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        BroadcastService broadcast = new BroadcastService(redis, messaging, new ObjectMapper());

        broadcast.broadcast("/topic/rooms/1", java.util.Map.of("content", "hi"));
        verify(messaging).convertAndSend(eq("/topic/rooms/1"), any(Object.class));
    }

    @Test
    void broadcastSkipsOwnRedisEchoButForwardsOthers() throws Exception {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        BroadcastService broadcast = new BroadcastService(redis, messaging, mapper);

        String own = mapper.writeValueAsString(new BroadcastService.Envelope(
                broadcast.instanceId, "/topic/rooms/1", "{\"content\":\"hi\"}"));
        broadcast.onRedisMessage(own);
        verify(messaging, never()).convertAndSend(anyString(), any(Object.class));

        String other = mapper.writeValueAsString(new BroadcastService.Envelope(
                "another-instance", "/topic/rooms/1", "{\"content\":\"hi\"}"));
        broadcast.onRedisMessage(other);
        verify(messaging).convertAndSend(eq("/topic/rooms/1"), any(Object.class));
    }

    @Test
    void rateLimiterBlocksAfterLimit() {
        RateLimiter limiter = new RateLimiter(2, 3);
        limiter.checkAuth("login:1.2.3.4:alice");
        limiter.checkAuth("login:1.2.3.4:alice");
        assertThatThrownBy(() -> limiter.checkAuth("login:1.2.3.4:alice"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("太頻繁");
        limiter.checkAuth("login:1.2.3.4:bob"); // different key unaffected
    }

    @Test
    void rateLimiterDegradesToMemoryWhenRedisDown() {
        // Real template pointing at a dead port: script execution fails and
        // the limiter must fall back to the in-memory window.
        org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory factory =
                new org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory(
                        new org.springframework.data.redis.connection.RedisStandaloneConfiguration("localhost", 6399),
                        org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration.builder()
                                .commandTimeout(java.time.Duration.ofMillis(300)).build());
        factory.afterPropertiesSet();
        StringRedisTemplate redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
        RateLimiter limiter = new RateLimiter(redis, 10, 60);
        assertThat(limiter.allow("k2", 1)).isTrue();
        assertThat(limiter.allow("k2", 1)).isFalse();
        factory.destroy();
    }

    @Test
    void imageUrlMustBeHttps() {
        assertThat(ChatService.validateImageUrl("https://example.com/a.png"))
                .isEqualTo("https://example.com/a.png");
        assertThatThrownBy(() -> ChatService.validateImageUrl("http://example.com/a.png"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ChatService.validateImageUrl("javascript:alert(1)"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ChatService.validateImageUrl("  "))
                .isInstanceOf(ApiException.class);
    }
}
