package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.llm.ConversationTurn;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConversationHistoryTest {

    @Test
    void noHistoryIsAnEmptyList() {
        assertThat(ConversationHistory.clean(null, 3, 1000, 2000)).isEmpty();
        assertThat(ConversationHistory.clean(List.of(new ConversationTurn("Hi?", "Hello")), 0, 1000, 2000)).isEmpty();
    }

    @Test
    void onlyTheLastTurnsAreKeptOldestFirst() {
        List<ConversationTurn> sent = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            sent.add(new ConversationTurn("Question " + i, "Answer " + i));
        }

        assertThat(ConversationHistory.clean(sent, 3, 1000, 2000)).extracting(ConversationTurn::question)
            .containsExactly("Question 3", "Question 4", "Question 5");
    }

    @Test
    void emptyTurnsAreDroppedAndAMissingAnswerIsBlank() {
        List<ConversationTurn> sent = Arrays.asList(null, new ConversationTurn("  ", "x"),
            new ConversationTurn(null, "x"), new ConversationTurn(" What is Ash Hospitality? ", null));

        assertThat(ConversationHistory.clean(sent, 3, 1000, 2000))
            .containsExactly(new ConversationTurn("What is Ash Hospitality?", ""));
    }

    @Test
    void longQuestionsAndAnswersAreShortened() {
        List<ConversationTurn> cleaned = ConversationHistory.clean(
            List.of(new ConversationTurn("q".repeat(50), "a".repeat(50))), 3, 10, 20);

        assertThat(cleaned.get(0).question()).isEqualTo("q".repeat(10) + " …");
        assertThat(cleaned.get(0).answer()).isEqualTo("a".repeat(20) + " …");
    }
}
