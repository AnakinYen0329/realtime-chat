package com.yensf.chat.web;

import com.yensf.chat.domain.*;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class Dtos {
    private Dtos() {}

    public record RegisterRequest(
            @NotBlank @Size(min = 3, max = 30) @Pattern(regexp = "\\S+", message = "帳號不可含空白") String username,
            @NotBlank @Email @Size(max = 120) String email,
            @NotBlank @Size(min = 8, max = 72) String password,
            @Size(max = 50) String displayName) {}

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}

    public record UserDto(Long id, String username, String displayName, boolean online) {
        public static UserDto of(AppUser u, boolean online) {
            return new UserDto(u.getId(), u.getUsername(), u.getDisplayName(), online);
        }
    }

    /** Room member with role + read position (for read receipts). */
    public record MemberDto(Long id, String username, String displayName, boolean online,
                            String role, long lastReadMessageId) {
        public static MemberDto of(RoomMember m, boolean online) {
            AppUser u = m.getUser();
            return new MemberDto(u.getId(), u.getUsername(), u.getDisplayName(), online,
                    m.getRole().name(), m.getLastReadMessageId());
        }
    }

    public record AuthResponse(String token, UserDto user) {}

    public record CreateGroupRequest(@NotBlank @Size(max = 80) String name,
                                     @Size(max = 100) List<Long> memberIds) {}
    public record DirectRequest(@NotNull Long userId) {}
    public record AddMemberRequest(@NotNull Long userId) {}
    public record RenameRoomRequest(@NotBlank @Size(max = 80) String name) {}
    public record FriendRequestBody(@NotNull Long userId) {}

    /** content may be blank only for IMAGE messages (caption). */
    public record SendMessageRequest(@Size(max = 2000) String content,
                                     @Size(max = 10) String type,
                                     @Size(max = 2048) String imageUrl,
                                     @Size(max = 64) String clientMessageId,
                                     Long replyToId) {
        public SendMessageRequest(String content) { this(content, null, null, null, null); }
    }
    public record ReactionRequest(@NotBlank @Size(max = 16) String emoji) {}
    /** Aggregated reactions for one message; reactedByMe is per requesting user. */
    public record ReactionDto(String emoji, long count, boolean reactedByMe) {}
    public record EditMessageRequest(@NotBlank @Size(max = 2000) String content) {}

    /**
     * event: CREATED / UPDATED / DELETED — same payload shape on the room topic
     * so clients can upsert by id. Deleted messages carry empty content.
     */
    public record MessageDto(Long id, Long roomId, Long senderId, String senderUsername,
                             String senderDisplayName, String type, String content, String imageUrl,
                             String clientMessageId, boolean deleted,
                             Instant createdAt, Instant editedAt, String event,
                             Long replyToId, String replyToSender, String replyToPreview,
                             List<ReactionDto> reactions) {
        public static MessageDto of(Message m) { return of(m, "CREATED", List.of()); }
        public static MessageDto of(Message m, String event) { return of(m, event, List.of()); }
        public static MessageDto of(Message m, String event, List<ReactionDto> reactions) {
            Message r = m.getReplyTo();
            String preview = null;
            if (r != null) {
                preview = r.isDeleted() ? "訊息已刪除"
                        : r.getType() == Message.Type.IMAGE ? "相片"
                        : r.getContent().length() > 80 ? r.getContent().substring(0, 80) + "…" : r.getContent();
            }
            return new MessageDto(m.getId(), m.getRoom().getId(), m.getSender().getId(),
                    m.getSender().getUsername(), m.getSender().getDisplayName(),
                    m.getType().name(), m.isDeleted() ? "" : m.getContent(),
                    m.isDeleted() ? null : m.getImageUrl(), m.getClientMessageId(),
                    m.isDeleted(), m.getCreatedAt(), m.getEditedAt(), event,
                    r == null ? null : r.getId(),
                    r == null ? null : r.getSender().getDisplayName(), preview,
                    m.isDeleted() ? List.of() : reactions);
        }
    }

    public record RoomDto(Long id, String name, String type, List<MemberDto> members,
                          MessageDto lastMessage, long unreadCount, Instant createdAt,
                          String inboxStatus) {}

    /** Cursor page: pass nextBeforeId as beforeId to load older messages. */
    public record MessagePage(List<MessageDto> messages, Long nextBeforeId, boolean hasMore) {}

    public record FriendDto(Long friendshipId, UserDto user, String status, String direction) {}
    public record FriendsResponse(List<FriendDto> friends, List<FriendDto> incoming,
                                  List<FriendDto> outgoing) {}

    public record TypingEvent(Long roomId, Long userId, String username, boolean typing) {}
    public record ReadEvent(Long roomId, Long userId, long lastReadMessageId) {}
    public record PresenceEvent(Long userId, String username, boolean online) {}
    public record RoomEvent(Long roomId, String kind) {}
}
