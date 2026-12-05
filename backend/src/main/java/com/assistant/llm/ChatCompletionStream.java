package com.assistant.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.concurrent.Flow;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads a streamed Chat Completions response, one line at a time, as the HTTP client receives
 * it. The response is server-sent events: {@code data: {...chunk...}} lines, each chunk holding
 * the next piece of text in {@code choices[0].delta.content}, and finally {@code data: [DONE]}.
 * Each non-empty piece goes to {@code onText} at once and is added to the full text.
 *
 * <p>A server that ignores {@code "stream": true} and replies with one ordinary JSON completion
 * is handled too: its text is handed over in one piece when the body ends.
 *
 * <p>Lines arrive on the HTTP client's threads, one at a time (the {@link Flow} contract); the
 * results are read only after the response has completed.
 */
final class ChatCompletionStream implements Flow.Subscriber<String> {

    private static final Logger log = LoggerFactory.getLogger(ChatCompletionStream.class);

    private final ObjectMapper json;
    private final Consumer<String> onText;
    private final long started = System.nanoTime();

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder plainBody = new StringBuilder();
    private boolean sawEvents;
    private boolean listenerFailed;
    private String finishReason = "";
    private String streamError;
    private JsonNode usage;
    private long firstTextAt;

    ChatCompletionStream(ObjectMapper json, Consumer<String> onText) {
        this.json = json;
        this.onText = onText;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(String line) {
        if (line.startsWith("data:")) {
            sawEvents = true;
            String data = line.substring(5).strip();
            if (!data.isEmpty() && !data.equals("[DONE]")) {
                chunk(data);
            }
        } else if (!sawEvents && !line.startsWith(":") && !line.startsWith("event:") && !line.startsWith("id:")
            && !line.startsWith("retry:")) {
            plainBody.append(line).append('\n');
        }
    }

    @Override
    public void onError(Throwable throwable) {
        // Reported to the caller through the response future.
    }

    @Override
    public void onComplete() {
        // Reported to the caller through the response future.
    }

    private void chunk(String data) {
        JsonNode chunk;
        try {
            chunk = json.readTree(data);
        } catch (IOException e) {
            log.warn("Skipping an unreadable stream chunk ({} characters)", data.length());
            return;
        }
        if (chunk.hasNonNull("error")) {
            streamError = chunk.path("error").path("message").asText(chunk.path("error").toString());
            return;
        }
        JsonNode choice = chunk.path("choices").path(0);
        emit(choice.path("delta").path("content").asText(""));
        if (choice.hasNonNull("finish_reason")) {
            finishReason = choice.path("finish_reason").asText("");
        }
        if (chunk.hasNonNull("usage")) {
            usage = chunk.path("usage");
        }
    }

    private void emit(String piece) {
        if (piece.isEmpty()) {
            return;
        }
        if (firstTextAt == 0) {
            firstTextAt = System.nanoTime();
        }
        text.append(piece);
        if (listenerFailed) {
            return;
        }
        try {
            onText.accept(piece);
        } catch (RuntimeException e) {
            // The full answer is still returned; only the live view stops.
            listenerFailed = true;
            log.warn("The answer's listener failed; the rest is not streamed", e);
        }
    }

    /** True once any text has been handed over: from then on the call can't be repeated. */
    boolean emittedText() {
        return firstTextAt != 0;
    }

    /** Milliseconds from the request to the first piece of text, or -1 if none came. */
    long millisToFirstText() {
        return firstTextAt == 0 ? -1 : (firstTextAt - started) / 1_000_000;
    }

    JsonNode usage() {
        return usage == null ? json.createObjectNode() : usage;
    }

    String finishReason() {
        return finishReason;
    }

    /**
     * The complete text once the body has ended.
     *
     * @throws LlmException if the server reported an error inside the stream, or the body was
     *                      neither events nor a completion
     */
    String fullText() {
        if (!sawEvents && !plainBody.isEmpty()) {
            try {
                JsonNode completion = json.readTree(plainBody.toString());
                JsonNode choice = completion.path("choices").path(0);
                finishReason = choice.path("finish_reason").asText("");
                usage = completion.path("usage");
                emit(choice.path("message").path("content").asText(""));
            } catch (IOException e) {
                throw new LlmException("The streamed answer was neither server-sent events nor a JSON completion");
            }
        }
        if (streamError != null && text.isEmpty()) {
            throw new LlmException("The model reported an error while streaming: " + streamError);
        }
        return text.toString();
    }
}
