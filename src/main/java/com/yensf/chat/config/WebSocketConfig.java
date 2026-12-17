package com.yensf.chat.config;

import com.yensf.chat.repository.MemberRepository;
import com.yensf.chat.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * STOMP over WebSocket at /ws. JWT is verified on the CONNECT frame
 * (Authorization: Bearer ...) because browsers cannot set headers on the
 * HTTP upgrade; unauthenticated CONNECTs are rejected. SUBSCRIBE to a room
 * topic additionally requires room membership, so a logged-in user cannot
 * listen in on rooms they do not belong to.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
    private static final Pattern ROOM_TOPIC = Pattern.compile("^/topic/rooms/(\\d+)(/.*)?$");

    private final JwtService jwt;
    private final MemberRepository members;
    private final String[] allowedOrigins;

    public WebSocketConfig(JwtService jwt, MemberRepository members,
                           @Value("${app.cors.allowed-origins:http://localhost:5174}") String origins) {
        this.jwt = jwt;
        this.members = members;
        this.allowedOrigins = Arrays.stream(origins.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).toArray(String[]::new);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ws-heartbeat-");
        scheduler.initialize();
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{10_000, 10_000})
                .setTaskScheduler(scheduler);
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws").setAllowedOriginPatterns(allowedOrigins)
                .addInterceptors(new org.springframework.web.socket.server.HandshakeInterceptor() {
                    @Override
                    public boolean beforeHandshake(
                            org.springframework.http.server.ServerHttpRequest request,
                            org.springframework.http.server.ServerHttpResponse response,
                            org.springframework.web.socket.WebSocketHandler wsHandler,
                            java.util.Map<String, Object> attributes) {
                        String cookie = request.getHeaders().getFirst(
                                org.springframework.http.HttpHeaders.COOKIE);
                        if (cookie != null) {
                            for (String part : cookie.split(";")) {
                                String[] kv = part.trim().split("=", 2);
                                if (kv.length == 2 && kv[0].equals(
                                        com.yensf.chat.security.AuthCookies.ACCESS)) {
                                    attributes.put("accessToken", kv[1]);
                                }
                            }
                        }
                        return true;
                    }
                    @Override
                    public void afterHandshake(
                            org.springframework.http.server.ServerHttpRequest request,
                            org.springframework.http.server.ServerHttpResponse response,
                            org.springframework.web.socket.WebSocketHandler wsHandler,
                            Exception exception) {}
                });
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor =
                        MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null || accessor.getCommand() == null) return message;
                if (StompCommand.CONNECT.equals(accessor.getCommand())) {
                    String header = accessor.getFirstNativeHeader("Authorization");
                    String token = (header != null && header.startsWith("Bearer "))
                            ? header.substring(7) : null;
                    if (token == null && accessor.getSessionAttributes() != null
                            && accessor.getSessionAttributes().get("accessToken") instanceof String c) {
                        token = c;
                    }
                    Long userId = token != null ? jwt.parseUserId(token) : null;
                    if (userId == null) throw new IllegalArgumentException("未登入或 token 無效");
                    accessor.setUser(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
                } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                    Long userId = userIdOf(accessor);
                    String destination = accessor.getDestination();
                    if (userId == null || destination == null)
                        throw new IllegalArgumentException("未登入");
                    Matcher m = ROOM_TOPIC.matcher(destination);
                    if (m.matches()) {
                        Long roomId = Long.valueOf(m.group(1));
                        if (!members.existsByRoomIdAndUserId(roomId, userId))
                            throw new IllegalArgumentException("你不是這個聊天室的成員");
                    } else if (!destination.equals("/topic/presence")) {
                        throw new IllegalArgumentException("不允許訂閱此主題");
                    }
                }
                return message;
            }
        });
    }

    private Long userIdOf(StompHeaderAccessor accessor) {
        if (accessor.getUser() instanceof UsernamePasswordAuthenticationToken auth
                && auth.getPrincipal() instanceof Long id) return id;
        return null;
    }
}
