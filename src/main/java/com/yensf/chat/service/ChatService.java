package com.yensf.chat.service;

import com.yensf.chat.domain.*;
import com.yensf.chat.repository.*;
import com.yensf.chat.web.ApiException;
import com.yensf.chat.web.Dtos.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.*;

/**
 * Core chat logic. Messages are persisted to PostgreSQL first, then pushed
 * over WebSocket (via Redis Pub/Sub for multi-instance fan-out), so a message
 * is never lost just because the recipient was offline — history/unread are
 * always read back from the database.
 */
@Service
public class ChatService {
    private final UserRepository users;
    private final RoomRepository rooms;
    private final MemberRepository members;
    private final MessageRepository messages;
    private final BlockRepository blocks;
    private final PresenceService presence;
    private final BroadcastService broadcast;
    private final RateLimiter rateLimiter;
    private final ReactionRepository reactions;
    private final ImageStorageService imageStorage;
    private final FriendshipRepository friendships;
    public static final Set<String> ALLOWED_REACTIONS = Set.of("👍", "❤️", "😂", "😮", "😢", "🔥");

    public ChatService(UserRepository users, RoomRepository rooms, MemberRepository members,
                       MessageRepository messages, BlockRepository blocks,
                       PresenceService presence, BroadcastService broadcast, RateLimiter rateLimiter,
                       ReactionRepository reactions, ImageStorageService imageStorage,
                       FriendshipRepository friendships) {
        this.users = users; this.rooms = rooms; this.members = members;
        this.messages = messages; this.blocks = blocks;
        this.presence = presence; this.broadcast = broadcast; this.rateLimiter = rateLimiter;
        this.reactions = reactions; this.imageStorage = imageStorage; this.friendships = friendships;
    }

    // ---- rooms ----
    @Transactional
    public RoomDto createGroup(AppUser me, String name, List<Long> memberIds) {
        ChatRoom room = rooms.save(new ChatRoom(name.trim(), ChatRoom.Type.GROUP, null, me));
        members.save(new RoomMember(room, me, RoomMember.Role.OWNER));
        if (memberIds != null) {
            for (Long id : new LinkedHashSet<>(memberIds)) {
                if (id.equals(me.getId())) continue;
                users.findById(id).ifPresent(u -> members.save(new RoomMember(room, u)));
            }
        }
        return toDto(room, me);
    }

    /** Same pair always reuses the same DIRECT room (unique directKey). */
    @Transactional
    public RoomDto openDirect(AppUser me, Long otherId) {
        if (otherId.equals(me.getId())) throw ApiException.badRequest("不能跟自己聊天");
        AppUser other = users.findById(otherId)
                .orElseThrow(() -> ApiException.notFound("使用者不存在"));
        if (blocks.blockedEitherWay(me.getId(), otherId))
            throw ApiException.forbidden("無法與此使用者聊天");
        String key = Math.min(me.getId(), otherId) + ":" + Math.max(me.getId(), otherId);
        boolean friends = areFriends(me.getId(), otherId);
        ChatRoom room = rooms.findByDirectKey(key).orElseGet(() -> {
            ChatRoom r = rooms.save(new ChatRoom(null, ChatRoom.Type.DIRECT, key, me));
            members.save(new RoomMember(r, me));
            RoomMember theirs = new RoomMember(r, other);
            // Non-friend direct chats start in the recipient's message-request inbox.
            if (!friends) theirs.setInboxStatus(RoomMember.InboxStatus.REQUEST);
            members.save(theirs);
            return r;
        });
        if (friends) acceptInbox(room.getId(), me.getId()); // friendship auto-accepts
        return toDto(room, me);
    }

    @Transactional
    public RoomDto addMember(AppUser me, Long roomId, Long userId) {
        ChatRoom room = requireMemberRoom(me, roomId);
        if (room.getType() == ChatRoom.Type.DIRECT) throw ApiException.badRequest("一對一聊天室不能加人");
        AppUser target = users.findById(userId)
                .orElseThrow(() -> ApiException.notFound("使用者不存在"));
        if (!members.existsByRoomIdAndUserId(roomId, userId))
            members.save(new RoomMember(room, target));
        broadcastRoom(roomId, "MEMBERS_CHANGED");
        return toDto(room, me);
    }

    @Transactional
    public RoomDto renameRoom(AppUser me, Long roomId, String name) {
        ChatRoom room = requireOwner(me, roomId);
        room.setName(name.trim());
        broadcastRoom(roomId, "RENAMED");
        return toDto(room, me);
    }

    /** Owner removes someone else; anyone may remove themselves via leave(). */
    @Transactional
    public RoomDto removeMember(AppUser me, Long roomId, Long userId) {
        ChatRoom room = requireOwner(me, roomId);
        if (userId.equals(me.getId())) throw ApiException.badRequest("離開群組請用離開功能");
        RoomMember target = members.findByRoomIdAndUserId(roomId, userId)
                .orElseThrow(() -> ApiException.notFound("該使用者不在群組中"));
        members.delete(target);
        broadcastRoom(roomId, "MEMBERS_CHANGED");
        return toDto(room, me);
    }

    @Transactional
    public void leaveRoom(AppUser me, Long roomId) {
        ChatRoom room = requireMemberRoom(me, roomId);
        if (room.getType() == ChatRoom.Type.DIRECT)
            throw ApiException.badRequest("一對一聊天室不能離開");
        RoomMember mine = members.findByRoomIdAndUserId(roomId, me.getId()).orElseThrow();
        boolean wasOwner = mine.getRole() == RoomMember.Role.OWNER;
        members.delete(mine);
        if (wasOwner) {
            // Ownership passes to the longest-standing remaining member.
            members.findByRoomIdOrderByJoinedAtAscIdAsc(roomId).stream().findFirst()
                    .ifPresent(next -> next.setRole(RoomMember.Role.OWNER));
        }
        broadcastRoom(roomId, "MEMBERS_CHANGED");
    }

    public boolean areFriends(Long a, Long b) {
        String key = Math.min(a, b) + ":" + Math.max(a, b);
        return friendships.findByPairKey(key)
                .map(f -> f.getStatus() == Friendship.Status.ACCEPTED).orElse(false);
    }

    /** Accept a message request: room moves from request inbox to main list. */
    @Transactional
    public RoomDto acceptRequest(AppUser me, Long roomId) {
        ChatRoom room = requireMemberRoom(me, roomId);
        acceptInbox(roomId, me.getId());
        return toDto(room, me);
    }

    /** Decline a message request: hidden for me, sender can no longer message. */
    @Transactional
    public void declineRequest(AppUser me, Long roomId) {
        requireMemberRoom(me, roomId);
        members.findByRoomIdAndUserId(roomId, me.getId())
                .ifPresent(m -> m.setInboxStatus(RoomMember.InboxStatus.DECLINED));
    }

    private void acceptInbox(Long roomId, Long userId) {
        members.findByRoomIdAndUserId(roomId, userId).ifPresent(m -> {
            if (m.getInboxStatus() == RoomMember.InboxStatus.REQUEST)
                m.setInboxStatus(RoomMember.InboxStatus.ACCEPTED);
        });
    }

    @Transactional(readOnly = true)
    public List<RoomDto> myRooms(AppUser me) {
        List<RoomDto> out = new ArrayList<>();
        for (RoomMember m : members.findByUserId(me.getId())) {
            if (m.getInboxStatus() == RoomMember.InboxStatus.DECLINED) continue;
            out.add(toDto(m.getRoom(), me));
        }
        out.sort(Comparator.comparing(
                (RoomDto r) -> r.lastMessage() == null ? r.createdAt() : r.lastMessage().createdAt()).reversed());
        return out;
    }

    // ---- messages ----
    @Transactional
    public MessageDto send(AppUser me, Long roomId, String content) {
        return send(me, roomId, new SendMessageRequest(content));
    }

    @Transactional
    public MessageDto send(AppUser me, Long roomId, SendMessageRequest req) {
        ChatRoom room = requireMemberRoom(me, roomId);
        // Idempotent retry: same clientMessageId returns the original message.
        if (req.clientMessageId() != null && !req.clientMessageId().isBlank()) {
            var existing = messages.findBySenderIdAndClientMessageId(me.getId(), req.clientMessageId());
            if (existing.isPresent() && existing.get().getRoom().getId().equals(roomId))
                return MessageDto.of(existing.get());
        }
        if (room.getType() == ChatRoom.Type.DIRECT) {
            for (RoomMember m : members.findByRoomId(roomId)) {
                if (m.getUser().getId().equals(me.getId())) {
                    if (m.getInboxStatus() == RoomMember.InboxStatus.DECLINED)
                        throw ApiException.forbidden("你已拒絕這個對話");
                    // Replying to a message request accepts it.
                    if (m.getInboxStatus() == RoomMember.InboxStatus.REQUEST)
                        m.setInboxStatus(RoomMember.InboxStatus.ACCEPTED);
                } else {
                    if (blocks.blockedEitherWay(me.getId(), m.getUser().getId()))
                        throw ApiException.forbidden("無法與此使用者聊天");
                    if (m.getInboxStatus() == RoomMember.InboxStatus.DECLINED)
                        throw ApiException.forbidden("對方已拒絕訊息請求");
                }
            }
        }
        rateLimiter.checkMessage(me.getId());
        boolean image = "IMAGE".equalsIgnoreCase(req.type() == null ? "" : req.type());
        String text = req.content() == null ? "" : req.content().trim();
        String imageUrl = null;
        if (image) {
            imageUrl = validateImageUrl(req.imageUrl());
            if (text.length() > 500) throw ApiException.badRequest("圖片說明最長 500 字");
        } else {
            if (text.isEmpty()) throw ApiException.badRequest("訊息不可為空");
            if (text.length() > 2000) throw ApiException.badRequest("訊息最長 2000 字");
        }
        Message replyTo = null;
        if (req.replyToId() != null) {
            replyTo = messages.findById(req.replyToId())
                    .filter(m -> m.getRoom().getId().equals(roomId))
                    .orElseThrow(() -> ApiException.badRequest("引用的訊息不存在"));
        }
        Message saved = messages.save(new Message(room, me,
                image ? Message.Type.IMAGE : Message.Type.TEXT, text, imageUrl,
                blankToNull(req.clientMessageId()), replyTo));
        // Sender has by definition read up to their own message.
        members.findByRoomIdAndUserId(roomId, me.getId())
                .ifPresent(m -> m.setLastReadMessageId(saved.getId()));
        MessageDto dto = MessageDto.of(saved);
        broadcast.broadcast("/topic/rooms/" + roomId, dto);
        return dto;
    }

    /** File upload: validate+store first, then send as IMAGE with the stored URL. */
    @Transactional
    public MessageDto sendImageUpload(AppUser me, Long roomId,
                                      org.springframework.web.multipart.MultipartFile file,
                                      String caption, String clientMessageId, Long replyToId) {
        requireMemberRoom(me, roomId);
        String url = imageStorage.store(file);
        return send(me, roomId, new SendMessageRequest(
                caption == null ? "" : caption, "IMAGE", url, clientMessageId, replyToId));
    }

    @Transactional
    public MessageDto editMessage(AppUser me, Long roomId, Long messageId, String content) {
        requireMemberRoom(me, roomId);
        Message msg = requireOwnMessage(me, roomId, messageId);
        if (msg.isDeleted()) throw ApiException.badRequest("已刪除的訊息不能編輯");
        if (msg.getType() == Message.Type.IMAGE) throw ApiException.badRequest("圖片訊息不能編輯");
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) throw ApiException.badRequest("訊息不可為空");
        if (text.length() > 2000) throw ApiException.badRequest("訊息最長 2000 字");
        msg.edit(text);
        MessageDto dto = dtoWithReactions(me, msg, "UPDATED");
        broadcast.broadcast("/topic/rooms/" + roomId, dto);
        return dto;
    }

    @Transactional
    public MessageDto deleteMessage(AppUser me, Long roomId, Long messageId) {
        requireMemberRoom(me, roomId);
        Message msg = requireOwnMessage(me, roomId, messageId);
        if (!msg.isDeleted()) { msg.delete(); reactions.deleteByMessageId(msg.getId()); }
        MessageDto dto = MessageDto.of(msg, "DELETED");
        broadcast.broadcast("/topic/rooms/" + roomId, dto);
        return dto;
    }

    /** Cursor pagination backwards: newest page first, then beforeId = oldest id seen. */
    @Transactional(readOnly = true)
    public MessagePage history(AppUser me, Long roomId, Long beforeId, int size) {
        requireMemberRoom(me, roomId);
        int pageSize = Math.min(Math.max(size, 1), 100);
        long cursor = beforeId == null ? Long.MAX_VALUE : beforeId;
        List<Message> rows = messages.findByRoomIdAndIdLessThanOrderByIdDesc(
                roomId, cursor, PageRequest.of(0, pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        if (hasMore) rows = rows.subList(0, pageSize);
        List<MessageDto> dtos = dtosWithReactions(me, rows);
        Long next = dtos.isEmpty() ? null : dtos.get(dtos.size() - 1).id();
        return new MessagePage(dtos, next, hasMore);
    }

    @Transactional
    public ReadEvent markRead(AppUser me, Long roomId, Long upToMessageId) {
        requireMemberRoom(me, roomId);
        RoomMember member = members.findByRoomIdAndUserId(roomId, me.getId()).orElseThrow();
        // Clamp to this room's newest message so a stray id can't skip future unread.
        long max = messages.maxIdInRoom(roomId);
        long target = upToMessageId == null ? max : Math.min(upToMessageId, max);
        member.setLastReadMessageId(target);
        ReadEvent event = new ReadEvent(roomId, me.getId(), member.getLastReadMessageId());
        broadcast.broadcast("/topic/rooms/" + roomId + "/read", event);
        return event;
    }

    /** Toggle my reaction: same emoji again removes it, a different one replaces it. */
    @Transactional
    public MessageDto toggleReaction(AppUser me, Long roomId, Long messageId, String emoji) {
        requireMemberRoom(me, roomId);
        if (emoji == null || !ALLOWED_REACTIONS.contains(emoji.trim()))
            throw ApiException.badRequest("不支援的反應");
        Message msg = messages.findById(messageId)
                .filter(m -> m.getRoom().getId().equals(roomId))
                .orElseThrow(() -> ApiException.notFound("訊息不存在"));
        if (msg.isDeleted()) throw ApiException.badRequest("已刪除的訊息不能加反應");
        rateLimiter.checkMessage(me.getId());
        var existing = reactions.findByMessageIdAndUserId(messageId, me.getId());
        if (existing.isPresent() && existing.get().getEmoji().equals(emoji.trim())) {
            reactions.delete(existing.get());
        } else if (existing.isPresent()) {
            existing.get().setEmoji(emoji.trim());
        } else {
            reactions.save(new MessageReaction(msg, me, emoji.trim()));
        }
        reactions.flush();
        MessageDto dto = dtoWithReactions(me, msg, "UPDATED");
        broadcast.broadcast("/topic/rooms/" + roomId, dto);
        return dto;
    }

    private MessageDto dtoWithReactions(AppUser me, Message msg, String event) {
        return dtosWithReactions(me, List.of(msg), event).get(0);
    }

    private List<MessageDto> dtosWithReactions(AppUser me, List<Message> rows) {
        return dtosWithReactions(me, rows, "CREATED");
    }

    /** Batch-load reactions for a page (one query, no N+1), aggregated per emoji. */
    private List<MessageDto> dtosWithReactions(AppUser me, List<Message> rows, String event) {
        if (rows.isEmpty()) return List.of();
        Map<Long, List<MessageReaction>> byMessage = new HashMap<>();
        for (MessageReaction r : reactions.findByMessageIdIn(rows.stream().map(Message::getId).toList()))
            byMessage.computeIfAbsent(r.getMessage().getId(), k -> new ArrayList<>()).add(r);
        return rows.stream().map(m -> {
            Map<String, long[]> counts = new LinkedHashMap<>();
            Map<String, Boolean> mine = new HashMap<>();
            for (MessageReaction r : byMessage.getOrDefault(m.getId(), List.of())) {
                counts.computeIfAbsent(r.getEmoji(), k -> new long[1])[0]++;
                if (r.getUser().getId().equals(me.getId())) mine.put(r.getEmoji(), true);
            }
            List<ReactionDto> agg = counts.entrySet().stream()
                    .map(e -> new ReactionDto(e.getKey(), e.getValue()[0], mine.containsKey(e.getKey())))
                    .toList();
            return MessageDto.of(m, event, agg);
        }).toList();
    }

    public void typing(AppUser me, Long roomId, boolean typing) {
        requireMemberRoom(me, roomId);
        if (typing && !rateLimiter.allow("typing:" + me.getId() + ":" + roomId, 30)) return;
        broadcast.broadcast("/topic/rooms/" + roomId + "/typing",
                new TypingEvent(roomId, me.getId(), me.getUsername(), typing));
    }

    // ---- helpers ----
    @Transactional(readOnly = true)
    public ChatRoom requireMemberRoom(AppUser me, Long roomId) {
        ChatRoom room = rooms.findById(roomId)
                .orElseThrow(() -> ApiException.notFound("聊天室不存在"));
        if (!members.existsByRoomIdAndUserId(roomId, me.getId()))
            throw ApiException.forbidden("你不是這個聊天室的成員");
        return room;
    }

    @Transactional(readOnly = true)
    public boolean isMember(Long userId, Long roomId) {
        return members.existsByRoomIdAndUserId(roomId, userId);
    }

    private ChatRoom requireOwner(AppUser me, Long roomId) {
        ChatRoom room = requireMemberRoom(me, roomId);
        if (room.getType() == ChatRoom.Type.DIRECT)
            throw ApiException.badRequest("一對一聊天室不能這樣操作");
        RoomMember mine = members.findByRoomIdAndUserId(roomId, me.getId()).orElseThrow();
        if (mine.getRole() != RoomMember.Role.OWNER)
            throw ApiException.forbidden("只有群組建立者可以這樣操作");
        return room;
    }

    private Message requireOwnMessage(AppUser me, Long roomId, Long messageId) {
        Message msg = messages.findById(messageId)
                .filter(m -> m.getRoom().getId().equals(roomId))
                .orElseThrow(() -> ApiException.notFound("訊息不存在"));
        if (!msg.getSender().getId().equals(me.getId()))
            throw ApiException.forbidden("只能編輯或刪除自己的訊息");
        return msg;
    }

    /**
     * Image messages carry an https URL only; the server never fetches it
     * (no SSRF surface, no file storage to operate). Uploading files would
     * need object storage — evaluated and left out, see README limitations.
     */
    public static String validateImageUrl(String url) {
        if (url == null || url.isBlank()) throw ApiException.badRequest("圖片訊息需要圖片網址");
        String u = url.trim();
        if (u.length() > 2048) throw ApiException.badRequest("圖片網址太長");
        URI uri;
        try { uri = URI.create(u); } catch (Exception e) {
            throw ApiException.badRequest("圖片網址格式錯誤");
        }
        if (u.startsWith("/uploads/") && !u.contains("..")) return u;
        boolean localHttp = "http".equalsIgnoreCase(uri.getScheme())
                && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost()));
        if ((!"https".equalsIgnoreCase(uri.getScheme()) && !localHttp) || uri.getHost() == null)
            throw ApiException.badRequest("圖片網址必須是 https");
        return u;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private void broadcastRoom(Long roomId, String kind) {
        broadcast.broadcast("/topic/rooms/" + roomId + "/room", new RoomEvent(roomId, kind));
    }

    @Transactional(readOnly = true)
    public List<UserDto> searchUsers(AppUser me, String q) {
        PageRequest cap = PageRequest.of(0, 50);
        List<AppUser> found = (q == null || q.isBlank())
                ? users.findByIdNotOrderByUsernameAsc(me.getId(), cap)
                : users.search(q.trim(), me.getId(), cap);
        return found.stream()
                .filter(u -> !blocks.blockedEitherWay(me.getId(), u.getId()))
                .map(u -> UserDto.of(u, presence.isOnline(u.getId()))).toList();
    }

    private RoomDto toDto(ChatRoom room, AppUser me) {
        List<MemberDto> memberDtos = members.findByRoomIdOrderByJoinedAtAscIdAsc(room.getId()).stream()
                .map(m -> MemberDto.of(m, presence.isOnline(m.getUser().getId()))).toList();
        MessageDto last = messages.findTopByRoomIdOrderByIdDesc(room.getId())
                .map(m -> dtoWithReactions(me, m, "CREATED")).orElse(null);
        long unread = members.findByRoomIdAndUserId(room.getId(), me.getId())
                .map(m -> messages.countByRoomIdAndIdGreaterThanAndSenderIdNotAndDeletedAtIsNull(
                        room.getId(), m.getLastReadMessageId(), me.getId()))
                .orElse(0L);
        String displayName = room.getName();
        if (room.getType() == ChatRoom.Type.DIRECT) {
            displayName = memberDtos.stream()
                    .filter(u -> !u.id().equals(me.getId()))
                    .map(MemberDto::displayName).findFirst().orElse("聊天室");
        }
        String inbox = members.findByRoomIdAndUserId(room.getId(), me.getId())
                .map(m -> m.getInboxStatus().name()).orElse("ACCEPTED");
        return new RoomDto(room.getId(), displayName, room.getType().name(),
                memberDtos, last, unread, room.getCreatedAt(), inbox);
    }
}
