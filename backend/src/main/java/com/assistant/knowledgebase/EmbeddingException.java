package com.assistant.knowledgebase;

/** The embedding service failed. The message is for server logs, never for clients. */
public class EmbeddingException extends RuntimeException {

    public EmbeddingException(String message) {
        super(message);
    }

    public EmbeddingException(String message, Throwable cause) {
        super(message, cause);
    }
}
