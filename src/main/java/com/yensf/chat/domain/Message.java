package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "messages",
        indexes = @Index(name = "idx_messages_room_id", columnList = "room_id,id"),
        uniqueConstraints = @UniqueConstraint(name = "uq_messages_sender_client",
                columnNames = {"sender_id", "client_message_id"}))
public class Message {
    public enum Type { TEXT, IMAGE }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "room_id")
    private ChatRoom room;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sender_id")
    private AppUser sender;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, columnDefinition = "varchar(10) default 'TEXT'")
    private Type type = Type.TEXT;
    @Column(nullable = false, length = 2000)
    private String content;
    /** IMAGE messages only: https URL rendered by clients; server never fetches it. */
    @Column(length = 2048)
    private String imageUrl;
    /** Client-generated idempotency key: retrying a send returns the same message. */
    @Column(name = "client_message_id", length = 64)
    private String clientMessageId;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();
    private Instant editedAt;
    private Instant deletedAt;
    /** Quoted message this one replies to (same room, validated in service). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reply_to_id")
    private Message replyTo;

    protected Message() {}
    public Message(ChatRoom room, AppUser sender, String content) {
        this(room, sender, Type.TEXT, content, null, null);
    }
    public Message(ChatRoom room, AppUser sender, Type type, String content,
                   String imageUrl, String clientMessageId) {
        this(room, sender, type, content, imageUrl, clientMessageId, null);
    }
    public Message(ChatRoom room, AppUser sender, Type type, String content,
                   String imageUrl, String clientMessageId, Message replyTo) {
        this.room = room; this.sender = sender; this.type = type;
        this.content = content; this.imageUrl = imageUrl; this.clientMessageId = clientMessageId;
        this.replyTo = replyTo;
    }
    public void edit(String newContent) { this.content = newContent; this.editedAt = Instant.now(); }
    /** Soft delete: keep the row so history/read positions stay consistent. */
    public void delete() { this.content = ""; this.imageUrl = null; this.deletedAt = Instant.now(); }
    public boolean isDeleted() { return deletedAt != null; }

    public Long getId() { return id; }
    public ChatRoom getRoom() { return room; }
    public AppUser getSender() { return sender; }
    public Type getType() { return type; }
    public String getContent() { return content; }
    public String getImageUrl() { return imageUrl; }
    public String getClientMessageId() { return clientMessageId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getEditedAt() { return editedAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public Message getReplyTo() { return replyTo; }
}
