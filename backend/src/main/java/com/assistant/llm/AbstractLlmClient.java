package com.assistant.llm;

import com.assistant.config.AppProperties;
import com.assistant.decision.DecisionCatalog;
import com.assistant.decision.DecisionResult;
import com.assistant.knowledgebase.RetrievedChunk;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the two LLM calls do, independent of the model's API: which prompts are sent, how the
 * decomposition is parsed, and how refusals, truncation and "not in the knowledge base"
 * replies are handled. A subclass only sends one system + user prompt to its model
 * ({@link #invoke}) and maps the model's stop reason onto {@link Reply}.
 */
abstract class AbstractLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(AbstractLlmClient.class);
    private static final Pattern CLOSING_TAG =
        Pattern.compile("</(turn|visitor|assistant|conversation|documents?|question)", Pattern.CASE_INSENSITIVE);

    protected final ObjectMapper objectMapper;
    protected final PromptTemplates prompts;
    protected final DecompositionParser parser;
    protected final AppProperties.Bedrock settings;

    protected AbstractLlmClient(ObjectMapper objectMapper, PromptTemplates prompts, DecompositionParser parser,
                                AppProperties props) {
        this.objectMapper = objectMapper;
        this.prompts = prompts;
        this.parser = parser;
        this.settings = props.bedrock();
    }

    /**
     * Sends one system + user prompt and returns the model's text.
     *
     * @param schema JSON schema the reply must follow, or null for free text
     * @throws LlmException if the model can't be reached or answers with an error
     */
    protected abstract Reply invoke(String purpose, String system, String user, Map<String, Object> schema);

    /**
     * Like {@link #invoke} for free text, handing the text to {@code onText} piece by piece as the
     * model writes it. By default the model's whole reply is handed over at once.
     */
    protected Reply invokeStreaming(String purpose, String system, String user, Consumer<String> onText) {
        Reply reply = invoke(purpose, system, user, null);
        onText.accept(reply.text());
        return reply;
    }

    @Override
    public Decomposition understand(String question, List<ConversationTurn> history, List<RetrievedChunk> context) {
        String system = prompts.render(PromptTemplates.DECOMPOSITION_SYSTEM,
            Map.of("decision_catalog", DecisionCatalog.promptText()));
        String user = prompts.render(PromptTemplates.DECOMPOSITION_USER, Map.of(
            "conversation", formatConversation(history),
            "documents", formatDocuments(context),
            "question", question));

        Reply reply = invoke("decomposition", system, user,
            settings.llmStructuredOutput() ? DecompositionSchema.SCHEMA : null);
        if (reply.isRefusal()) {
            log.warn("Decomposition declined by the model (stop_reason=refusal)");
            return Decomposition.fallback("The model declined to analyse the question");
        }
        if (reply.isTruncated()) {
            log.warn("Decomposition hit max_tokens; using the fallback");
            return Decomposition.fallback("The model's reply was cut off");
        }
        return parser.parse(reply.text());
    }

    @Override
    public String generateAnswer(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                                 List<RetrievedChunk> context) {
        return finishAnswer(invoke("answer", prompts.render(PromptTemplates.ANSWER_SYSTEM, Map.of()),
            answerPrompt(question, history, decisions, context), null));
    }

    @Override
    public String streamAnswer(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                               List<RetrievedChunk> context, Consumer<String> onText) {
        return finishAnswer(invokeStreaming("answer", prompts.render(PromptTemplates.ANSWER_SYSTEM, Map.of()),
            answerPrompt(question, history, decisions, context), onText));
    }

    private String answerPrompt(String question, List<ConversationTurn> history, List<DecisionResult> decisions,
                                List<RetrievedChunk> context) {
        return prompts.render(PromptTemplates.ANSWER_USER, Map.of(
            "conversation", formatConversation(history),
            "documents", formatDocuments(context),
            "decisions", formatDecisions(decisions),
            "question", question));
    }

    /** The model's reply as the answer the pipeline expects: refusals, the not-found marker, truncation. */
    private String finishAnswer(Reply reply) {
        if (reply.isRefusal()) {
            log.warn("Answer declined by the model (stop_reason=refusal)");
            return NOT_IN_KNOWLEDGE_BASE;
        }
        String text = reply.text().strip();
        if (text.isEmpty()) {
            throw new LlmException("The model returned an empty answer (stop_reason=" + reply.stopReason() + ")");
        }
        if (text.startsWith(NOT_IN_KNOWLEDGE_BASE)) {
            return NOT_IN_KNOWLEDGE_BASE;
        }
        if (text.contains(NOT_IN_KNOWLEDGE_BASE)) {
            // A partial answer followed by the marker: keep the answer, drop the marker.
            text = text.replace(NOT_IN_KNOWLEDGE_BASE, "").strip();
            if (text.isEmpty()) {
                return NOT_IN_KNOWLEDGE_BASE;
            }
        }
        if (reply.isTruncated()) {
            log.warn("Answer hit max_tokens ({}); returning it truncated", settings.llmMaxTokens());
            text = text + " …";
        }
        return text;
    }

    /** Retrieved chunks as labelled documents; the label is the exact citation format. */
    static String formatDocuments(List<RetrievedChunk> chunks) {
        if (chunks.isEmpty()) {
            return "(none)";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            RetrievedChunk chunk = chunks.get(i);
            out.append("<document index=\"").append(i + 1).append("\" source=\"")
                .append(chunk.citation().replace("\"", "'")).append("\">\n")
                // A chunk can't close its own tag and pose as the next instruction block.
                .append(chunk.text().replace("</document", "</ document").strip())
                .append("\n</document>\n");
        }
        return out.toString().strip();
    }

    /**
     * Earlier turns, oldest first. They come from the client, so a turn can't close its own tags
     * and pose as part of the prompt.
     */
    static String formatConversation(List<ConversationTurn> history) {
        if (history.isEmpty()) {
            return "(none: this is the visitor's first question)";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < history.size(); i++) {
            ConversationTurn turn = history.get(i);
            out.append("<turn index=\"").append(i + 1).append("\">\n<visitor>\n")
                .append(neutralizeTags(turn.question())).append("\n</visitor>\n<assistant>\n")
                .append(neutralizeTags(turn.answer())).append("\n</assistant>\n</turn>\n");
        }
        return out.toString().strip();
    }

    private static String neutralizeTags(String text) {
        return CLOSING_TAG.matcher(text == null ? "" : text.strip()).replaceAll("</ $1");
    }

    String formatDecisions(List<DecisionResult> decisions) {
        if (decisions.isEmpty()) {
            return "(none: no structured decision was needed for this question)";
        }
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(decisions);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialise decision results", e);
        }
    }

    record Reply(String text, String stopReason) {

        boolean isRefusal() {
            return "refusal".equals(stopReason);
        }

        boolean isTruncated() {
            return "max_tokens".equals(stopReason);
        }
    }
}
