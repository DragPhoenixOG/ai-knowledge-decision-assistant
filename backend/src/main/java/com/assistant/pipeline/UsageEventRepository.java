package com.assistant.pipeline;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UsageEventRepository extends JpaRepository<UsageEvent, UUID> {

    long countByOrganizationIdAndEventType(UUID organizationId, UsageEventType eventType);
}
