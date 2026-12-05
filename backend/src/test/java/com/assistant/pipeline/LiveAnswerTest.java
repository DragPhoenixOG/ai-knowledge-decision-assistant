package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.pipeline.AskDtos.Reference;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LiveAnswerTest {

    private static final UUID DOCUMENT = UUID.randomUUID();
    private static final List<RetrievedChunk> CHUNKS = List.of(
        new RetrievedChunk(UUID.randomUUID(), DOCUMENT, "Hotel_Services.pdf", 1, "Breakfast is from 07:00.", 0.8, 0.1, 0.6));

    private record Shown(String text, List<Reference> references) {
    }

    @Test
    void anUnfinishedCitationIsHeldBackUntilItCloses() {
        assertThat(LiveAnswer.visible("Breakfast is from **07:00** (Hotel_Serv")).isEqualTo("Breakfast is from **07:00** ");
        assertThat(LiveAnswer.visible("Breakfast is from **07:00** (Hotel_Services.pdf — Page 1). Lunch"))
            .isEqualTo("Breakfast is from **07:00** (Hotel_Services.pdf — Page 1). Lunch");
    }

    @Test
    void anOpenBracketLongAgoIsNotACitationAndIsShown() {
        String text = "Rooms (all of them " + "x".repeat(LiveAnswer.MAX_HELD_CITATION);
        assertThat(LiveAnswer.visible(text)).isEqualTo(text);
    }

    @Test
    void theNotFoundMarkerIsNeverShown() {
        assertThat(LiveAnswer.visible("NOT_IN_")).isEmpty();
        assertThat(LiveAnswer.visible("NOT_IN_KNOWLEDGE_BASE")).isEmpty();
        assertThat(LiveAnswer.visible("  NOT_IN_KNOWLEDGE_BASE and more")).isEmpty();
        // After a partial answer it is dropped, as in the final answer; a word growing into it waits.
        assertThat(LiveAnswer.visible("Breakfast is at 07:00. NOT_IN_KNOW")).isEqualTo("Breakfast is at 07:00. ");
        assertThat(LiveAnswer.visible("Breakfast is at 07:00.\nNOT_IN_KNOWLEDGE_BASE")).isEqualTo("Breakfast is at 07:00.\n");
        // Ordinary words that merely start like it are shown.
        assertThat(LiveAnswer.visible("No, pets are NOT allowed")).isEqualTo("No, pets are NOT allowed");
    }

    @Test
    void aThinkingBlockIsHiddenWhileOpenAndRemovedOnceClosed() {
        assertThat(LiveAnswer.visible("<thi")).isEmpty();
        assertThat(LiveAnswer.visible("<think>The fee is on page 1")).isEmpty();
        assertThat(LiveAnswer.visible("<think>The fee is on page 1</think>\nSmoking costs")).isEqualTo("Smoking costs");
    }

    @Test
    void nothingIsShownUntilOpenedThenTheTextSoFarWithNumberedCitations() {
        List<Shown> shown = new ArrayList<>();
        LiveAnswer answer = new LiveAnswer(CHUNKS, page -> "https://example.test/doc#page=" + page.page(),
            (text, references) -> shown.add(new Shown(text, references)));

        answer.append("Breakfast is from **07:00** ");
        answer.append("(Hotel_Services.pdf — Page 1).");
        assertThat(shown).as("not opened yet").isEmpty();

        answer.open();
        assertThat(shown).singleElement().satisfies(s -> {
            assertThat(s.text()).isEqualTo("Breakfast is from **07:00** [1].");
            assertThat(s.references()).singleElement().satisfies(r -> {
                assertThat(r.number()).isEqualTo(1);
                assertThat(r.url()).isEqualTo("https://example.test/doc#page=1");
            });
        });
    }

    @Test
    void beforeTheFirstCitationNoPagesAreListed() {
        List<Shown> shown = new ArrayList<>();
        LiveAnswer answer = new LiveAnswer(CHUNKS, page -> "u", (text, references) -> shown.add(new Shown(text, references)));
        answer.open();
        answer.append("Breakfast is from 07:00");

        assertThat(shown).singleElement().satisfies(s -> assertThat(s.references()).isEmpty());
        assertThat(Citations.cite("Breakfast is from 07:00", CHUNKS, page -> "u").references())
            .as("the finished answer still falls back to the best pages").hasSize(1);
    }
}
