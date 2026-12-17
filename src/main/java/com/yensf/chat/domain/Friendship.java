package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

/** One row per pair (pairKey = "minId:maxId"); status moves PENDING -> ACCEPTED. */
@Entity
@Table(name = "friendships", uniqueConstraints = @UniqueConstraint(columnNames = {"pair_key"}))
public class Friendship {
    public enum Status { PENDING, ACCEPTED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "pair_key", nullable = false, length = 40)
    private String pairKey;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private AppUser requester;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private AppUser addressee;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status = Status.PENDING;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected Friendship() {}
    public Friendship(AppUser requester, AppUser addressee) {
        this.requester = requester; this.addressee = addressee;
        this.pairKey = Math.min(requester.getId(), addressee.getId())
                + ":" + Math.max(requester.getId(), addressee.getId());
    }
    public void accept() { this.status = Status.ACCEPTED; }
    public Long getId() { return id; }
    public String getPairKey() { return pairKey; }
    public AppUser getRequester() { return requester; }
    public AppUser getAddressee() { return addressee; }
    public Status getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
