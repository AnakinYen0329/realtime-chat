package com.yensf.chat.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "chat_rooms")
public class ChatRoom {
    public enum Type { DIRECT, GROUP }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(length = 80)
    private String name;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Type type;
    /** For DIRECT rooms: "minUserId:maxUserId" so the same pair reuses one room. */
    @Column(unique = true, length = 40)
    private String directKey;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private AppUser createdBy;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected ChatRoom() {}
    public ChatRoom(String name, Type type, String directKey, AppUser createdBy) {
        this.name = name; this.type = type; this.directKey = directKey; this.createdBy = createdBy;
    }
    public void setName(String name) { this.name = name; }
    public Long getId() { return id; }
    public String getName() { return name; }
    public Type getType() { return type; }
    public String getDirectKey() { return directKey; }
    public AppUser getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
}
