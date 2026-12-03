package com.assistant.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UsageEventRepository extends JpaRepository<UsageEvent, UUID> {

    long countByOrganizationIdAndEventType(UUID organizationId, UsageEventType eventType);

    @Query(value = """
        SELECT event_type AS type, count(*) AS count
        FROM usage_events
        WHERE organization_id = :orgId
        GROUP BY event_type
        """, nativeQuery = true)
    List<TypeCount> countByType(@Param("orgId") UUID organizationId);

    /** Per UTC day and type, since {@code since}; days with no events are absent. */
    @Query(value = """
        SELECT to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD') AS day, event_type AS type, count(*) AS count
        FROM usage_events
        WHERE organization_id = :orgId AND created_at >= :since
        GROUP BY 1, 2
        """, nativeQuery = true)
    List<DailyTypeCount> countByDayAndType(@Param("orgId") UUID organizationId, @Param("since") Instant since);

    interface TypeCount {
        String getType();
        long getCount();
    }

    interface DailyTypeCount {
        String getDay();
        String getType();
        long getCount();
    }
}
