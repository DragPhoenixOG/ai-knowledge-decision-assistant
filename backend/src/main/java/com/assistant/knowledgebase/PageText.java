package com.assistant.knowledgebase;

/** Text extracted from one PDF page; {@code pageNumber} is 1-based. */
public record PageText(int pageNumber, String text) {
}
