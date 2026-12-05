package com.assistant.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.pipeline.SmallTalk.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class SmallTalkTest {

    @Test
    void recognisesMessagesThatAreOnlySmallTalk() {
        assertThat(SmallTalk.classify("Hi")).contains(Kind.GREETING);
        assertThat(SmallTalk.classify("hello there!!")).contains(Kind.GREETING);
        assertThat(SmallTalk.classify("Good morning 👋")).contains(Kind.GREETING);
        assertThat(SmallTalk.classify("Hey, how are you?")).contains(Kind.HOW_ARE_YOU);
        assertThat(SmallTalk.classify("Thank you so much!")).contains(Kind.THANKS);
        assertThat(SmallTalk.classify("ok thanks")).contains(Kind.THANKS);
        assertThat(SmallTalk.classify("Thanks, bye")).contains(Kind.GOODBYE);
        assertThat(SmallTalk.classify("Who are you?")).contains(Kind.ABOUT);
        assertThat(SmallTalk.classify("hi, what can you help me with?")).contains(Kind.ABOUT);
    }

    @Test
    void aQuestionWithAGreetingIsStillAQuestion() {
        assertThat(SmallTalk.classify("Hi, what time do you open?")).isEmpty();
        assertThat(SmallTalk.classify("Thanks, and how much is the Butter Chicken?")).isEmpty();
        assertThat(SmallTalk.classify("How are refunds handled?")).isEmpty();
        assertThat(SmallTalk.classify("Do you deliver in USD?")).isEmpty();
        assertThat(SmallTalk.classify("   ")).isEmpty();
    }

    @Test
    void repliesNameTheOrganizationAndWhatCanBeAsked() {
        List<String> topics = List.of("Delivery and Takeaway Policy", "Menu and Pricing");
        assertThat(SmallTalk.reply(Kind.GREETING, "Vicky's Restro", topics)).isEqualTo(
            "Hello, and welcome to Vicky's Restro! I can help with questions about Delivery and Takeaway Policy"
                + " and Menu and Pricing. What would you like to know?");
        assertThat(SmallTalk.reply(Kind.ABOUT, "Globex Corporation", topics))
            .startsWith("I'm Globex Corporation's assistant.");
        assertThat(SmallTalk.offer("Acme", List.of("A", "B", "C", "D", "E", "F", "G")))
            .isEqualTo("I can help with questions about A, B, C, D, E, F and more.");
        assertThat(SmallTalk.offer("Acme", List.of())).contains("haven't been added yet");
        assertThat(SmallTalk.possessive("Ash Partners")).isEqualTo("Ash Partners'");
    }
}
