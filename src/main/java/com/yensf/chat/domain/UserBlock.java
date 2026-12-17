package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "user_blocks", uniqueConstraints = @UniqueConstraint(columnNames = {"blocker_id", "blocked_id"}))
public class UserBlock {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "blocker_id")
    private AppUser blocker;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "blocked_id")
    private AppUser blocked;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected UserBlock() {}
    public UserBlock(AppUser blocker, AppUser blocked) { this.blocker = blocker; this.blocked = blocked; }
    public Long getId() { return id; }
    public AppUser getBlocker() { return blocker; }
    public AppUser getBlocked() { return blocked; }
    public Instant getCreatedAt() { return createdAt; }
}
