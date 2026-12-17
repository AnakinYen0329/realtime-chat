package com.yensf.chat.ws;

import com.yensf.chat.domain.AppUser;
import com.yensf.chat.service.*;
import com.yensf.chat.web.Dtos.*;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.Map;

/**
 * STOMP endpoints:
 *   /app/rooms/{id}/send    -> saved to DB, broadcast to /topic/rooms/{id}
 *   /app/rooms/{id}/typing  -> /topic/rooms/{id}/typing (not persisted)
 *   /app/rooms/{id}/read    -> /topic/rooms/{id}/read
 * Presence changes broadcast to /topic/presence.
 */
@Controller
public class ChatWsController {
    private final AuthService auth;
    private final ChatService chat;
    private final PresenceService presence;
    private final BroadcastService broadcast;

    public ChatWsController(AuthService auth, ChatService chat,
                            PresenceService presence, BroadcastService broadcast) {
        this.auth = auth; this.chat = chat; this.presence = presence; this.broadcast = broadcast;
    }

    @MessageMapping("/rooms/{roomId}/send")
    public void send(@DestinationVariable Long roomId, @Payload Map<String, String> body, Principal principal) {
        AppUser me = auth.requireUser(userId(principal));
        Long replyToId = null;
        try { if (body.get("replyToId") != null) replyToId = Long.valueOf(body.get("replyToId")); }
        catch (NumberFormatException ignored) { /* invalid quote id is dropped */ }
        chat.send(me, roomId, new SendMessageRequest(
                body.getOrDefault("content", ""), body.get("type"),
                body.get("imageUrl"), body.get("clientMessageId"), replyToId));
    }

    @MessageMapping("/rooms/{roomId}/typing")
    public void typing(@DestinationVariable Long roomId, @Payload Map<String, Boolean> body, Principal principal) {
        AppUser me = auth.requireUser(userId(principal));
        chat.typing(me, roomId, Boolean.TRUE.equals(body.get("typing")));
    }

    @MessageMapping("/rooms/{roomId}/read")
    public void read(@DestinationVariable Long roomId, Principal principal) {
        AppUser me = auth.requireUser(userId(principal));
        chat.markRead(me, roomId, null);
    }

    @EventListener
    public void onConnect(SessionConnectedEvent event) {
        Long id = userId(event.getUser());
        if (id == null) return;
        // Only broadcast on the first session; extra tabs stay quiet.
        if (presence.markOnline(id, sessionId(event))) authUserQuietly(id, true);
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        Long id = userId(event.getUser());
        if (id == null) return;
        // Only broadcast when the last session closes.
        if (presence.markOffline(id, event.getSessionId())) authUserQuietly(id, false);
    }

    private String sessionId(SessionConnectedEvent event) {
        Object v = event.getMessage().getHeaders().get("simpSessionId");
        return v == null ? null : String.valueOf(v);
    }

    private void authUserQuietly(Long id, boolean online) {
        try {
            AppUser u = auth.requireUser(id);
            broadcast.broadcast("/topic/presence", new PresenceEvent(u.getId(), u.getUsername(), online));
        } catch (Exception ignored) { /* user deleted mid-session */ }
    }

    private Long userId(Principal p) {
        if (p == null) return null;
        Object principal = (p instanceof org.springframework.security.core.Authentication a)
                ? a.getPrincipal() : p.getName();
        if (principal instanceof Long l) return l;
        try { return Long.valueOf(String.valueOf(principal)); } catch (Exception e) { return null; }
    }
}
