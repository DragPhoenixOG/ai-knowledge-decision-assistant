package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.pipeline.AskDtos.Reference;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CitationsTest {

    private static final List<RetrievedChunk> CHUNKS = List.of(
        chunk("Scholarship_Rules.pdf", 1), chunk("Scholarship_Rules.pdf", 1), chunk("Scholarship_Rules.pdf", 2),
        chunk("Attendance_Policy.pdf", 12), chunk("Academic_Calendar.pdf", 3));

    @Test
    void referencesAreTheRetrievedPagesTheAnswerCitesInOrderOfMention() {
        String answer = "Attendance must be 75% (attendance_policy.pdf - page 12). You qualify "
            + "(Scholarship_Rules.pdf — Page 1), see also Scholarship_Rules.pdf, p. 2 and Fees.pdf — Page 9.";

        assertThat(Citations.referencesFor(answer, CHUNKS)).containsExactly(
            new Reference("Attendance_Policy.pdf", 12),
            new Reference("Scholarship_Rules.pdf", 1),
            new Reference("Scholarship_Rules.pdf", 2));   // Fees.pdf wasn't retrieved: never a reference
    }

    @Test
    void pageNumbersMustMatchExactlyAndAnUncitedAnswerFallsBackToTheTopPages() {
        // "Page 1" is not page 12.
        assertThat(Citations.referencesFor("See Attendance_Policy.pdf — Page 1 and Scholarship_Rules.pdf — Page 2.",
            CHUNKS)).containsExactly(new Reference("Scholarship_Rules.pdf", 2));
        assertThat(Citations.referencesFor("Yes, you can.", CHUNKS)).containsExactly(
            new Reference("Scholarship_Rules.pdf", 1),
            new Reference("Scholarship_Rules.pdf", 2),
            new Reference("Attendance_Policy.pdf", 12));
    }

    private static RetrievedChunk chunk(String document, int page) {
        return new RetrievedChunk(UUID.randomUUID(), UUID.randomUUID(), document, page, "text", 0.5, 0.1, 0.38);
    }
}
