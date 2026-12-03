package com.assistant.pipeline;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;

/** One countable event for the dashboard's Usage page. */
@Entity
@Table(name = "usage_events")
public class UsageEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 30, updatable = false)
    private UsageEventType eventType;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected UsageEvent() {
    }

    public UsageEvent(UUID organizationId, UsageEventType eventType) {
        this.organizationId = organizationId;
        this.eventType = eventType;
    }

    public UUID getId() { return id; }
    public UUID getOrganizationId() { return organizationId; }
    public UsageEventType getEventType() { return eventType; }
    public Instant getCreatedAt() { return createdAt; }
}
