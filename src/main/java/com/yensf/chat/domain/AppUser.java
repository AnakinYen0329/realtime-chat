package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "app_users")
public class AppUser {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, unique = true, length = 30)
    private String username;
    @Column(nullable = false, unique = true, length = 120)
    private String email;
    @Column(nullable = false)
    private String passwordHash;
    @Column(nullable = false, length = 50)
    private String displayName;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected AppUser() {}
    public AppUser(String username, String email, String passwordHash, String displayName) {
        this.username = username; this.email = email;
        this.passwordHash = passwordHash; this.displayName = displayName;
    }
    public Long getId() { return id; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getDisplayName() { return displayName; }
    public Instant getCreatedAt() { return createdAt; }
}
