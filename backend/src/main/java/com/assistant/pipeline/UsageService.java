package com.assistant.pipeline;

import com.assistant.common.ApiException;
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
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The dashboard's Usage page: counts from {@code usage_events}, recent questions from {@code qa_log}. */
@Service
public class UsageService {

    static final int DAYS = 14;
    public static final int DEFAULT_QUESTIONS = 20;
    public static final int MAX_QUESTIONS = 100;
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

    /** Which questions the Usage page lists. The totals and the daily series always count every question. */
    public enum QuestionFilter {
        ALL(Set.of(QaOutcome.values())),
        ANSWERED(Set.of(QaOutcome.ANSWERED)),
        /** Not in the documents, or the AI service failed: the visitor didn't get an answer. */
        UNANSWERED(Set.of(QaOutcome.NOT_IN_KNOWLEDGE_BASE, QaOutcome.FAILED));

        private final Set<QaOutcome> outcomes;

        QuestionFilter(Set<QaOutcome> outcomes) {
            this.outcomes = outcomes;
        }
    }

    @Transactional(readOnly = true)
    public Usage forOrganization(UUID organizationId) {
        return forOrganization(organizationId, QuestionFilter.ALL, DEFAULT_QUESTIONS);
    }

    /**
     * @param filter which outcomes the question list shows
     * @param limit  how many of the newest matching questions to list, 1 to {@link #MAX_QUESTIONS}
     */
    @Transactional(readOnly = true)
    public Usage forOrganization(UUID organizationId, QuestionFilter filter, int limit) {
        if (limit < 1 || limit > MAX_QUESTIONS) {
            throw ApiException.badRequest("INVALID_PARAMETER",
                "Invalid value for 'limit': use a number from 1 to " + MAX_QUESTIONS + ".");
        }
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

        // One extra row tells whether there are more to show.
        Limit oneMore = Limit.of(limit + 1);
        List<QaLog> rows = filter == QuestionFilter.ALL
            ? qaLogs.findByOrganizationIdOrderByCreatedAtDesc(organizationId, oneMore)
            : qaLogs.findByOrganizationIdAndOutcomeInOrderByCreatedAtDesc(organizationId, filter.outcomes, oneMore);
        List<RecentQuestion> recent = rows.stream()
            .limit(limit)
            .map(row -> new RecentQuestion(row.getQuestion(), row.getOutcome(), row.getAnswer(),
                references(row.getReferencesJson()), row.getCreatedAt()))
            .toList();

        return new Usage(
            new Totals(totals.getOrDefault(UsageEventType.QUESTION_ASKED, 0L),
                totals.getOrDefault(UsageEventType.ANSWERED, 0L),
                totals.getOrDefault(UsageEventType.UNABLE_TO_ANSWER, 0L)),
            days, filter, recent, rows.size() > limit);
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

    /**
     * @param questionFilter      the filter {@code recentQuestions} was listed with
     * @param moreQuestions       whether older questions match the filter beyond {@code recentQuestions}
     */
    public record Usage(Totals totals, List<Day> days, QuestionFilter questionFilter,
                        List<RecentQuestion> recentQuestions, boolean moreQuestions) {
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
