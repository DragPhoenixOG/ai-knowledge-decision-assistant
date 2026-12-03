package com.assistant.pipeline;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QaLogRepository extends JpaRepository<QaLog, UUID> {

    List<QaLog> findTop20ByOrganizationIdOrderByCreatedAtDesc(UUID organizationId);
}
