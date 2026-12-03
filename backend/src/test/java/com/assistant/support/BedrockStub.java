package com.assistant.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TEST ONLY. A local HTTP server that speaks just enough of the Bedrock Runtime
 * InvokeModel API for the real AWS SDK client to talk to it: Titan embeddings and
 * Anthropic Messages responses, plus scripted faults (throttling, 5xx, access denied,
 * slow responses). Lets tests exercise the SDK's real retry and timeout behaviour, which a
 * mocked client would skip.
 */
public final class BedrockStub implements AutoCloseable {

    /** A scripted response: an AWS-style error, or a successful one after {@code delayMs}. */
    public record Fault(int status, String errorType, String message, long delayMs) {

        public static Fault error(int status, String errorType, String message) {
            return new Fault(status, errorType, message, 0);
        }

        public static Fault slow(long delayMs) {
            return new Fault(200, null, null, delayMs);
        }
    }

    /** One model family (Titan or Claude): its scripted faults and the requests it received. */
    public static final class Endpoint {
        private final Deque<Fault> script = new ConcurrentLinkedDeque<>();
        private final AtomicInteger requests = new AtomicInteger();
        private volatile Fault always;

        /** The next {@code times} requests get this fault, then normal responses resume. */
        public Endpoint failNext(int times, Fault fault) {
            for (int i = 0; i < times; i++) {
                script.add(fault);
            }
            return this;
        }

        /** Every request gets this fault until {@link #reset}. */
        public Endpoint failAlways(Fault fault) {
            always = fault;
            return this;
        }

        public int requests() {
            return requests.get();
        }

        public void reset() {
            script.clear();
            always = null;
            requests.set(0);
        }

        private Fault next() {
            Fault fault = always;
            return fault != null ? fault : script.poll();
        }
    }

    private static final Pattern SOURCE = Pattern.compile("source=\"([^\"]+)\"");

    private final HttpServer server;
    private final ExecutorService executor;
    private final ObjectMapper json = new ObjectMapper();
    private final Endpoint titan = new Endpoint();
    private final Endpoint claude = new Endpoint();

    private BedrockStub(HttpServer server, ExecutorService executor) {
        this.server = server;
        this.executor = executor;
    }

    public static BedrockStub start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ExecutorService executor = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "bedrock-stub");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            BedrockStub stub = new BedrockStub(server, executor);
            server.createContext("/", stub::handle);
            server.start();
            return stub;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the Bedrock stub", e);
        }
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    public Endpoint titan() {
        return titan;
    }

    public Endpoint claude() {
        return claude;
    }

    public void reset() {
        titan.reset();
        claude.reset();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ handling

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getRawPath(); // /model/{modelId}/invoke
            byte[] request = exchange.getRequestBody().readAllBytes();
            boolean isTitan = path.contains("titan");
            Endpoint endpoint = isTitan ? titan : claude;
            endpoint.requests.incrementAndGet();

            Fault fault = endpoint.next();
            if (fault != null && fault.delayMs() > 0) {
                sleep(fault.delayMs());
            }
            if (fault != null && fault.status() != 200) {
                Map<String, Object> body = Map.of("message", fault.message());
                exchange.getResponseHeaders().add("x-amzn-ErrorType", fault.errorType());
                exchange.getResponseHeaders().add("x-amzn-RequestId", "stub-request-id-0001");
                send(exchange, fault.status(), body);
                return;
            }
            send(exchange, 200, isTitan ? embedding() : message(json.readTree(request)));
        } catch (IOException e) {
            // The client gave up (attempt timeout) before the response was written.
        }
    }

    private static Map<String, Object> embedding() {
        // The same unit vector for every text: every chunk is a perfect vector match, so
        // retrieval always finds something and the request reaches the LLM.
        double[] vector = new double[1024];
        Arrays.fill(vector, 1 / Math.sqrt(1024));
        return Map.of("embedding", vector, "inputTextTokenCount", 5);
    }

    /** An Anthropic Messages response: a decomposition for call #1, a cited answer for call #2. */
    private static Map<String, Object> message(JsonNode request) {
        String text;
        if (request.path("output_config").has("format")) {
            text = """
                {"question_type":"policy","intent":"Find the attendance rule.","facts":{"year":null,\
                "gpa":null,"gpa_scale":null,"has_sports_scholarship":null,"has_other_scholarship":null,\
                "extracurricular_activities":null,"topics":["attendance"]},"decisions":[]}""";
        } else {
            Matcher source = SOURCE.matcher(request.path("messages").path(0).path("content").asText());
            text = "Students must attend at least 75 percent of lectures."
                + (source.find() ? " (" + source.group(1) + ")" : "");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "msg_stub");
        body.put("type", "message");
        body.put("role", "assistant");
        body.put("content", List.of(Map.of("type", "text", "text", text)));
        body.put("stop_reason", "end_turn");
        body.put("usage", Map.of("input_tokens", 100, "output_tokens", 20));
        return body;
    }

    private void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
