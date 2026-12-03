package com.assistant.tenant;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssistantRepository extends JpaRepository<Assistant, UUID> {

    /** Public lookup used to identify the organization behind an /api/ask call. */
    Optional<Assistant> findByToken(String token);

    Optional<Assistant> findByOrganizationId(UUID organizationId);
}
