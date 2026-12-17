package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

/** One reaction per user per message (Messenger-style): re-clicking removes, another emoji replaces. */
@Entity
@Table(name = "message_reactions",
        uniqueConstraints = @UniqueConstraint(name = "uq_reaction_message_user",
                columnNames = {"message_id", "user_id"}),
        indexes = @Index(name = "idx_reactions_message", columnList = "message_id"))
public class MessageReaction {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "message_id")
    private Message message;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private AppUser user;
    @Column(nullable = false, length = 16)
    private String emoji;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected MessageReaction() {}
    public MessageReaction(Message message, AppUser user, String emoji) {
        this.message = message; this.user = user; this.emoji = emoji;
    }
    public void setEmoji(String emoji) { this.emoji = emoji; }
    public Long getId() { return id; }
    public Message getMessage() { return message; }
    public AppUser getUser() { return user; }
    public String getEmoji() { return emoji; }
}
