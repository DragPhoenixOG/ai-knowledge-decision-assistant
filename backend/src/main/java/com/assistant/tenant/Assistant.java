package com.assistant.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;

/**
 * An organization's public chat assistant. The token is the only thing visitors (and
 * the embed widget) ever see; it is kept apart from the internal organization id so it
 * can be rotated in place if leaked.
 */
@Entity
@Table(name = "assistants")
public class Assistant {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(nullable = false, length = 64, unique = true)
    private String token;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "regenerated_at")
    private Instant regeneratedAt;

    protected Assistant() {
    }

    public Assistant(UUID organizationId, String token) {
        this.organizationId = organizationId;
        this.token = token;
    }

    /** Replaces the token; the old one stops resolving as soon as this is committed. */
    public void rotateToken(String newToken) {
        this.token = newToken;
        this.regeneratedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public String getToken() { return token; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getRegeneratedAt() { return regeneratedAt; }
}
