package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.pipeline.AskDtos.Reference;
import com.assistant.pipeline.Citations.Cited;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CitationsTest {

    private static final UUID SCHOLARSHIP = UUID.randomUUID();
    private static final UUID ATTENDANCE = UUID.randomUUID();
    private static final List<RetrievedChunk> CHUNKS = List.of(
        chunk(SCHOLARSHIP, "Scholarship_Rules.pdf", 1), chunk(SCHOLARSHIP, "Scholarship_Rules.pdf", 1),
        chunk(SCHOLARSHIP, "Scholarship_Rules.pdf", 2), chunk(ATTENDANCE, "Attendance_Policy.pdf", 12),
        chunk(UUID.randomUUID(), "Academic_Calendar.pdf", 3));

    @Test
    void citationsBecomeMarkersNumberedInOrderOfFirstMention() {
        String answer = "Attendance must be **75%** (attendance_policy.pdf - page 12). You qualify "
            + "(Scholarship_Rules.pdf — Page 1), see also Scholarship_Rules.pdf, p. 2 and Fees.pdf — Page 9. "
            + "Again, 75% (Attendance_Policy.pdf — Page 12).";

        Cited cited = cite(answer);

        assertThat(cited.answer()).isEqualTo("Attendance must be **75%** [1]. You qualify [2], see also [3] "
            + "and Fees.pdf — Page 9. Again, 75% [1].");   // Fees.pdf wasn't retrieved: never a reference
        assertThat(cited.references()).containsExactly(
            new Reference(1, "Attendance_Policy.pdf", "Attendance Policy", 12, "link:" + ATTENDANCE + "#12"),
            new Reference(2, "Scholarship_Rules.pdf", "Scholarship Rules", 1, "link:" + SCHOLARSHIP + "#1"),
            new Reference(3, "Scholarship_Rules.pdf", "Scholarship Rules", 2, "link:" + SCHOLARSHIP + "#2"));
    }

    @Test
    void severalCitationsInOneParenthesisBecomeAdjacentMarkers() {
        assertThat(cite("- Smoking rules apply (Scholarship_Rules.pdf — Page 1, Scholarship_Rules.pdf — Page 2)\n"
            + "- Both pages (Scholarship_Rules.pdf — Pages 2; Scholarship_Rules.pdf — Page 2)").answer())
            .isEqualTo("- Smoking rules apply [1][2]\n- Both pages [2]");
    }

    @Test
    void pageNumbersMustMatchExactlyAndAnUncitedAnswerFallsBackToTheTopPages() {
        // "Page 1" is not page 12.
        Cited cited = cite("See Attendance_Policy.pdf — Page 1 and Scholarship_Rules.pdf — Page 2.");
        assertThat(cited.answer()).isEqualTo("See Attendance_Policy.pdf — Page 1 and [1].");
        assertThat(cited.references()).extracting(Reference::document, Reference::page)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("Scholarship_Rules.pdf", 2));

        Cited uncited = cite("Yes, you can.");
        assertThat(uncited.answer()).isEqualTo("Yes, you can.");
        assertThat(uncited.references()).extracting(Reference::number, Reference::document, Reference::page)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple(1, "Scholarship_Rules.pdf", 1),
                org.assertj.core.groups.Tuple.tuple(2, "Scholarship_Rules.pdf", 2),
                org.assertj.core.groups.Tuple.tuple(3, "Attendance_Policy.pdf", 12));
    }

    @Test
    void titlesAreReadable() {
        assertThat(Citations.title("Booking_and_Cancellation_Policy.pdf")).isEqualTo("Booking and Cancellation Policy");
        assertThat(Citations.title("Q3 report.PDF")).isEqualTo("Q3 report");
        assertThat(Citations.title(".pdf")).isEqualTo(".pdf");
    }

    private static Cited cite(String answer) {
        return Citations.cite(answer, CHUNKS, page -> "link:" + page.documentId() + "#" + page.page());
    }

    private static RetrievedChunk chunk(UUID documentId, String document, int page) {
        return new RetrievedChunk(UUID.randomUUID(), documentId, document, page, "text", 0.5, 0.1, 0.38);
    }
}
