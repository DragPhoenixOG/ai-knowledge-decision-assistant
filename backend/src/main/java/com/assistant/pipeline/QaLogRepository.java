package com.assistant.pipeline;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QaLogRepository extends JpaRepository<QaLog, UUID> {

    List<QaLog> findTop20ByOrganizationIdOrderByCreatedAtDesc(UUID organizationId);

    List<QaLog> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId, Limit limit);

    List<QaLog> findByOrganizationIdAndOutcomeInOrderByCreatedAtDesc(UUID organizationId,
                                                                    Collection<QaOutcome> outcomes, Limit limit);
}
