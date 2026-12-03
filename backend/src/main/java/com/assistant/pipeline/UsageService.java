package com.assistant.pipeline;

import com.assistant.pipeline.AskDtos.Reference;
import com.assistant.pipeline.UsageEventRepository.DailyTypeCount;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The dashboard's Usage page: counts from {@code usage_events}, recent questions from {@code qa_log}. */
@Service
public class UsageService {

    static final int DAYS = 14;
    private static final TypeReference<List<Reference>> REFERENCES = new TypeReference<>() { };

    private final UsageEventRepository usageEvents;
    private final QaLogRepository qaLogs;
    private final ObjectMapper json;
    private final Clock clock;

    public UsageService(UsageEventRepository usageEvents, QaLogRepository qaLogs, ObjectMapper json) {
        this.usageEvents = usageEvents;
        this.qaLogs = qaLogs;
        this.json = json;
        this.clock = Clock.systemUTC();
    }

    @Transactional(readOnly = true)
    public Usage forOrganization(UUID organizationId) {
        Map<UsageEventType, Long> totals = new EnumMap<>(UsageEventType.class);
        usageEvents.countByType(organizationId)
            .forEach(c -> totals.put(UsageEventType.valueOf(c.getType()), c.getCount()));

        // The last DAYS days in UTC, oldest first, including empty days.
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate first = today.minusDays(DAYS - 1);
        Instant since = first.atStartOfDay(ZoneOffset.UTC).toInstant();
        Map<String, Map<UsageEventType, Long>> byDay = new HashMap<>();
        for (DailyTypeCount c : usageEvents.countByDayAndType(organizationId, since)) {
            byDay.computeIfAbsent(c.getDay(), d -> new EnumMap<>(UsageEventType.class))
                .put(UsageEventType.valueOf(c.getType()), c.getCount());
        }
        List<Day> days = new ArrayList<>(DAYS);
        for (LocalDate day = first; !day.isAfter(today); day = day.plusDays(1)) {
            Map<UsageEventType, Long> counts = byDay.getOrDefault(day.toString(), Map.of());
            days.add(new Day(day.toString(), counts.getOrDefault(UsageEventType.QUESTION_ASKED, 0L),
                counts.getOrDefault(UsageEventType.ANSWERED, 0L),
                counts.getOrDefault(UsageEventType.UNABLE_TO_ANSWER, 0L)));
        }

        List<RecentQuestion> recent = qaLogs.findTop20ByOrganizationIdOrderByCreatedAtDesc(organizationId).stream()
            .map(row -> new RecentQuestion(row.getQuestion(), row.getOutcome(), row.getAnswer(),
                references(row.getReferencesJson()), row.getCreatedAt()))
            .toList();

        return new Usage(
            new Totals(totals.getOrDefault(UsageEventType.QUESTION_ASKED, 0L),
                totals.getOrDefault(UsageEventType.ANSWERED, 0L),
                totals.getOrDefault(UsageEventType.UNABLE_TO_ANSWER, 0L)),
            days, recent);
    }

    private List<Reference> references(String referencesJson) {
        if (referencesJson == null) {
            return List.of();
        }
        try {
            return json.readValue(referencesJson, REFERENCES);
        } catch (Exception e) {
            return List.of();
        }
    }

    public record Usage(Totals totals, List<Day> days, List<RecentQuestion> recentQuestions) {
    }

    public record Totals(long questionsAsked, long answered, long unableToAnswer) {
    }

    /** One UTC day ({@code yyyy-MM-dd}). */
    public record Day(String date, long questionsAsked, long answered, long unableToAnswer) {
    }

    /** {@code answer} is null when the pipeline failed (outcome FAILED). */
    public record RecentQuestion(String question, QaOutcome outcome, String answer, List<Reference> references,
                                 Instant askedAt) {
    }
}
