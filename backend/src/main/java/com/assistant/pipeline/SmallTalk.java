package com.assistant.pipeline;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Greetings, thanks, goodbyes and "who are you?": messages that are not questions about the
 * documents. They are answered here, warmly and without a search, so they never come back as
 * "not found" or with page references. A message counts only if it is nothing but small talk:
 * "hi, what time do you open?" is a question and goes through the normal pipeline.
 */
final class SmallTalk {

    enum Kind { GREETING, HOW_ARE_YOU, THANKS, GOODBYE, ABOUT }

    /** How many document titles a reply lists before "and more". */
    private static final int MAX_TOPICS = 6;

    private static final String GREETING =
        "(?:hi|hii+|hello|hey|hiya|howdy|namaste|greetings|good (?:morning|afternoon|evening|day))(?: there| all| everyone)?";
    private static final Pattern LEADING_GREETING = Pattern.compile("^" + GREETING + "\\b ?");
    private static final Pattern ONLY_GREETING = Pattern.compile("^(?:" + GREETING + " ?)+$");
    private static final Pattern HOW_ARE_YOU = Pattern.compile(
        "^(?:how are you(?: doing| today)?|how r u|how is it going|hows it going|how's it going|how do you do|whats up|what's up|sup)$");
    private static final Pattern THANKS = Pattern.compile(
        "^(?:(?:ok(?:ay)?|great|perfect|awesome|cool|got it|nice) ?)?(?:thanks?(?: you)?|thank you|thx|ty|cheers|many thanks)"
            + "(?: (?:so much|very much|a lot|a ton|again|for (?:the|your) help|for helping))*$");
    private static final Pattern GOODBYE = Pattern.compile(
        "^(?:(?:ok(?:ay)?|thanks?|thank you) ?)?(?:bye(?: bye)?|goodbye|see (?:you|ya)(?: later| soon)?|good night|take care)$");
    private static final Pattern ABOUT = Pattern.compile(
        "^(?:who are you|what are you|what can you do|what do you do|what can you help(?: me)? with|how can you help(?: me)?"
            + "|what can i ask(?: you)?|what do you know|help|can you help me|are you a (?:bot|robot|human|person))$");

    private SmallTalk() {
    }

    static Optional<Kind> classify(String message) {
        String text = normalize(message);
        if (text.isEmpty()) {
            return Optional.empty();
        }
        if (ONLY_GREETING.matcher(text).matches()) {
            return Optional.of(Kind.GREETING);
        }
        String rest = LEADING_GREETING.matcher(text).replaceFirst("").strip();
        if (HOW_ARE_YOU.matcher(rest).matches()) {
            return Optional.of(Kind.HOW_ARE_YOU);
        }
        if (THANKS.matcher(rest).matches()) {
            return Optional.of(Kind.THANKS);
        }
        if (GOODBYE.matcher(rest).matches()) {
            return Optional.of(Kind.GOODBYE);
        }
        if (ABOUT.matcher(rest).matches()) {
            return Optional.of(Kind.ABOUT);
        }
        return Optional.empty();
    }

    /**
     * @param topics readable titles of the organization's documents, e.g. "Menu and Pricing"
     */
    static String reply(Kind kind, String organization, List<String> topics) {
        return switch (kind) {
            case GREETING -> "Hello, and welcome to " + organization + "! " + offer(organization, topics)
                + " What would you like to know?";
            case HOW_ARE_YOU -> "I'm doing well, thanks for asking! " + offer(organization, topics)
                + " What can I help you with?";
            case THANKS -> "You're welcome! If there's anything else you'd like to know about " + organization
                + ", just ask.";
            case GOODBYE -> "Thanks for stopping by, and goodbye! Come back any time you have a question about "
                + organization + ".";
            case ABOUT -> "I'm " + possessive(organization) + " assistant. I answer questions using "
                + possessive(organization) + " own documents, and I link each answer to the page it comes from. "
                + offer(organization, topics);
        };
    }

    /** "I can help with questions about Menu and Pricing, … and more." */
    static String offer(String organization, List<String> topics) {
        if (topics.isEmpty()) {
            return possessive(organization) + " documents haven't been added yet, so I can't answer questions"
                + " about them right now.";
        }
        List<String> shown = topics.subList(0, Math.min(MAX_TOPICS, topics.size()));
        String list = topics.size() > MAX_TOPICS
            ? String.join(", ", shown) + " and more"
            : shown.size() == 1 ? shown.get(0)
            : String.join(", ", shown.subList(0, shown.size() - 1)) + " and " + shown.get(shown.size() - 1);
        return "I can help with questions about " + list + ".";
    }

    static String possessive(String name) {
        return name.endsWith("s") || name.endsWith("S") ? name + "'" : name + "'s";
    }

    /** Lower case, without punctuation, emoji or repeated spaces: "Hi there!! 👋" is "hi there". */
    private static String normalize(String message) {
        return message.toLowerCase(Locale.ROOT)
            .replace('’', '\'')
            .replaceAll("[^\\p{L}\\p{N}' ]+", " ")
            .replaceAll("\\s+", " ")
            .strip();
    }
}
