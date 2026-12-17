package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "room_members", uniqueConstraints = @UniqueConstraint(columnNames = {"room_id", "user_id"}))
public class RoomMember {
    public enum Role { OWNER, MEMBER }
    /** DIRECT rooms: non-friend senders land in the recipient's message-request inbox. */
    public enum InboxStatus { ACCEPTED, REQUEST, DECLINED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "room_id")
    private ChatRoom room;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private AppUser user;
    /** Highest message id this member has read; unread = messages after it from others. */
    @Column(nullable = false)
    private long lastReadMessageId = 0;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10) default 'MEMBER'")
    private Role role = Role.MEMBER;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10) default 'ACCEPTED'")
    private InboxStatus inboxStatus = InboxStatus.ACCEPTED;
    @Column(nullable = false)
    private Instant joinedAt = Instant.now();

    protected RoomMember() {}
    public RoomMember(ChatRoom room, AppUser user) { this(room, user, Role.MEMBER); }
    public RoomMember(ChatRoom room, AppUser user, Role role) {
        this.room = room; this.user = user; this.role = role;
    }
    public Long getId() { return id; }
    public ChatRoom getRoom() { return room; }
    public AppUser getUser() { return user; }
    public long getLastReadMessageId() { return lastReadMessageId; }
    public void setLastReadMessageId(long v) { this.lastReadMessageId = Math.max(this.lastReadMessageId, v); }
    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }
    public Instant getJoinedAt() { return joinedAt; }
    public InboxStatus getInboxStatus() { return inboxStatus; }
    public void setInboxStatus(InboxStatus s) { this.inboxStatus = s; }
}
