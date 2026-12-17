package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * One refresh-token grant. Only the SHA-256 hash is stored; the raw token
 * lives in an httpOnly cookie. Rotation revokes the presented row and issues
 * a new one in the same family; presenting an already-revoked token is reuse
 * (likely theft) and revokes the whole family.
 */
@Entity
@Table(name = "refresh_tokens", indexes = @Index(name = "idx_refresh_family", columnList = "family_id"))
public class RefreshToken {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private AppUser user;
    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;
    @Column(name = "family_id", nullable = false, length = 36)
    private String familyId;
    @Column(nullable = false)
    private Instant expiresAt;
    private Instant revokedAt;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected RefreshToken() {}
    public RefreshToken(AppUser user, String tokenHash, String familyId, Instant expiresAt) {
        this.user = user; this.tokenHash = tokenHash;
        this.familyId = familyId; this.expiresAt = expiresAt;
    }
    public void revoke() { if (revokedAt == null) revokedAt = Instant.now(); }
    public boolean isRevoked() { return revokedAt != null; }
    public boolean isExpired() { return expiresAt.isBefore(Instant.now()); }
    public Long getId() { return id; }
    public AppUser getUser() { return user; }
    public String getFamilyId() { return familyId; }
}
