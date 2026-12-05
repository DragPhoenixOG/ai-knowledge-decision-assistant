package com.assistant.pipeline;

import com.assistant.common.ApiException;
import com.assistant.common.GlobalExceptionHandler;
import com.assistant.pipeline.AskDtos.AskRequest;
import com.assistant.pipeline.AskDtos.AskResponse;
import com.assistant.pipeline.AskDtos.Reference;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Public question endpoints used by the embed widget and the standalone assistant page.
 * No login: the assistant token in the body identifies the organization.
 *
 * <ul>
 *   <li>{@code POST /api/ask}: the finished answer as one JSON response.</li>
 *   <li>{@code POST /api/ask/stream}: the same answer as server-sent events while it is being
 *       written, so the visitor starts reading after the first words instead of the last.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/ask")
public class AskController {

    private static final Logger log = LoggerFactory.getLogger(AskController.class);

    /** Longer than any answer can take: both LLM calls are bounded well within this. */
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(5);

    /** Live text of the answer: {@code text} replaces what was shown before. */
    public record AnswerSoFar(String text, List<Reference> references) {
    }

    private final AskPipelineService pipeline;
    private final GlobalExceptionHandler errors;
    /** One thread per streamed answer, waiting on the network; virtual threads cost almost nothing. */
    private final ExecutorService streams = Executors.newVirtualThreadPerTaskExecutor();

    public AskController(AskPipelineService pipeline, GlobalExceptionHandler errors) {
        this.pipeline = pipeline;
        this.errors = errors;
    }

    @PreDestroy
    void shutdown() {
        streams.shutdownNow();
    }

    @PostMapping
    public AskResponse ask(@RequestBody AskRequest request) {
        if (request == null) {
            throw ApiException.badRequest("MALFORMED_REQUEST", "Request body is missing.");
        }
        return pipeline.process(request.assistantToken(), request.question(), request.history());
    }

    /**
     * The answer as server-sent events, each with a JSON body:
     * <ul>
     *   <li>{@code answer}: {@link AnswerSoFar}, the whole answer so far, every few tens of
     *       milliseconds while the model writes. Not sent when there is nothing to show (e.g. the
     *       documents don't cover the question).</li>
     *   <li>{@code done}: the {@link AskResponse}, exactly as {@code POST /api/ask} returns it. It
     *       replaces the live text. Always the last event of a successful answer.</li>
     *   <li>{@code error}: an {@code ApiError} with the code and message {@code POST /api/ask}
     *       would have returned, e.g. {@code LLM_UNAVAILABLE}. The last event.</li>
     * </ul>
     * Problems found before the answer starts (unknown token, empty or oversized question) are
     * ordinary JSON errors with their HTTP status, as for {@code POST /api/ask}.
     */
    @PostMapping("/stream")
    public SseEmitter askStream(@RequestBody AskRequest request) {
        if (request == null) {
            throw ApiException.badRequest("MALFORMED_REQUEST", "Request body is missing.");
        }
        AskPipelineService.Question question =
            pipeline.prepare(request.assistantToken(), request.question(), request.history());

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
        Events events = new Events(emitter);
        streams.execute(() -> {
            try {
                AskResponse response = pipeline.answer(question,
                    (text, references) -> events.send("answer", new AnswerSoFar(text, references)));
                events.send("done", response);
            } catch (RuntimeException e) {
                events.send("error", errors.errorBody(e));
            } finally {
                emitter.complete();
            }
        });
        return emitter;
    }

    /** Sends events until the visitor goes away; after that the answer is still finished and logged. */
    private static final class Events {

        private final SseEmitter emitter;
        private volatile boolean gone;

        Events(SseEmitter emitter) {
            this.emitter = emitter;
            emitter.onTimeout(() -> gone = true);
            emitter.onError(e -> gone = true);
        }

        synchronized void send(String name, Object data) {
            if (gone) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                gone = true;
                log.debug("The visitor left before the answer was finished: {}", e.toString());
            }
        }
    }
}
